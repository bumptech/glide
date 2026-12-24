/*
 * Copyright (C) 2011 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.bumptech.glide.disklrucache;

import android.annotation.TargetApi;
import android.os.Build.VERSION;
import android.os.Build.VERSION_CODES;
import android.os.StrictMode;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * A cache that uses a bounded amount of space on a filesystem. Each cache
 * entry has a string key and a single value. Each key must match
 * the regex <strong>[a-z0-9_-]{1,120}</strong>. Values are byte sequences,
 * accessible as streams or files. Each value must be between {@code 0} and
 * {@code Integer.MAX_VALUE} bytes in length.
 *
 * <p>The cache stores its data in a directory on the filesystem. This
 * directory must be exclusive to the cache; the cache may delete or overwrite
 * files from its directory. It is an error for multiple processes to use the
 * same cache directory at the same time.
 *
 * <p>This cache limits the number of bytes that it will store on the
 * filesystem. When the number of stored bytes exceeds the limit, the cache will
 * remove entries in the background until the limit is satisfied. The limit is
 * not strict: the cache may temporarily exceed it while waiting for files to be
 * deleted. The limit does not include filesystem overhead or the cache
 * journal so space-sensitive applications should set a conservative limit.
 *
 * <p>Clients call {@link #edit} to create or update the value of an entry. An
 * entry may have only one editor at one time; if a value is not available to be
 * edited then {@link #edit} will return null.
 * <ul>
 * <li>When an entry is being <strong>created</strong> it is necessary to
 * supply a value; the empty value should be used as a placeholder if necessary.
 * <li>When an entry is being <strong>edited</strong>, it is not necessary
 * to supply new data; the value defaults to its previous value.
 * </ul>
 * Every {@link #edit} call must be matched by a call to {@link Editor#commit}
 * or {@link Editor#abort}. Committing is atomic: a read observes the value as
 * it was before or after the commit.
 *
 * <p>Clients call {@link #get} to read a snapshot of an entry. The read will
 * observe the value at the time that {@link #get} was called. Updates and
 * removals after the call do not impact ongoing reads.
 *
 * <p>This class is tolerant of some I/O errors. If files are missing from the
 * filesystem, the corresponding entries will be dropped from the cache. If
 * an error occurs while writing a cache value, the edit will fail silently.
 * Callers should handle other problems by catching {@code IOException} and
 * responding appropriately.
 */
public final class DiskLruCache implements Closeable {
  static final String JOURNAL_FILE = "journal";
  static final String JOURNAL_FILE_TEMP = "journal.tmp";
  static final String JOURNAL_FILE_BACKUP = "journal.bkp";
  static final String MAGIC = "libcore.io.DiskLruCache";
  static final String VERSION_1 = "1";
  static final String VALUE_COUNT = "1";
  static final long ANY_SEQUENCE_NUMBER = -1;
  private static final String CLEAN = "CLEAN";
  private static final String DIRTY = "DIRTY";
  private static final String REMOVE = "REMOVE";
  private static final String READ = "READ";

  /*
   * This cache uses a journal file named "journal". A typical journal file
   * looks like this:
   *     libcore.io.DiskLruCache
   *     1
   *     100
   *     1
   *
   *     CLEAN 3400330d1dfc7f3f7f4b8d4d803dfcf6 832
   *     DIRTY 335c4c6028171cfddfbaae1a9c313c52
   *     CLEAN 335c4c6028171cfddfbaae1a9c313c52 3934
   *     REMOVE 335c4c6028171cfddfbaae1a9c313c52
   *     DIRTY 1ab96a171faeeee38496d8b330771a7a
   *     CLEAN 1ab96a171faeeee38496d8b330771a7a 1600
   *     READ 335c4c6028171cfddfbaae1a9c313c52
   *     READ 3400330d1dfc7f3f7f4b8d4d803dfcf6
   *
   * The first five lines of the journal form its header. They are the
   * constant string "libcore.io.DiskLruCache", the disk cache's version,
   * the application's version, the value count (always 1), and a blank line.
   *
   * Each of the subsequent lines in the file is a record of the state of a
   * cache entry. Each line contains space-separated values: a state, a key,
   * and optional state-specific values.
   *   o DIRTY lines track that an entry is actively being created or updated.
   *     Every successful DIRTY action should be followed by a CLEAN or REMOVE
   *     action. DIRTY lines without a matching CLEAN or REMOVE indicate that
   *     temporary files may need to be deleted.
   *   o CLEAN lines track a cache entry that has been successfully published
   *     and may be read. A publish line is followed by the length of its
   *     value.
   *   o READ lines track accesses for LRU.
   *   o REMOVE lines track entries that have been deleted.
   *
   * The journal file is appended to as cache operations occur. The journal may
   * occasionally be compacted by dropping redundant lines. A temporary file named
   * "journal.tmp" will be used during compaction; that file should be deleted if
   * it exists when the cache is opened.
   */

  private final File directory;
  private final File journalFile;
  private final File journalFileTmp;
  private final File journalFileBackup;
  private final int appVersion;
  private long maxSize;
  private long size = 0;
  private Writer journalWriter;
  private final LinkedHashMap<String, Entry> lruEntries;
  private final CompactHexLruIndex compactEntries;
  private int redundantOpCount;

  /**
   * To differentiate between old and current snapshots, each entry is given
   * a sequence number each time an edit is committed. A snapshot is stale if
   * its sequence number is not equal to its entry's sequence number.
   */
  private long nextSequenceNumber = 0;

  /** This cache uses a single background thread to evict entries. */
  final ThreadPoolExecutor executorService =
      new ThreadPoolExecutor(0, 1, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(),
          new DiskLruCacheThreadFactory());
  private final Callable<Void> cleanupCallable = new Callable<Void>() {
    public Void call() throws Exception {
      synchronized (DiskLruCache.this) {
        if (journalWriter == null) {
          return null; // Closed.
        }
        trimToSize();
        if (journalRebuildRequired()) {
          rebuildJournal();
          redundantOpCount = 0;
        }
      }
      return null;
    }
  };

  private DiskLruCache(File directory, int appVersion, long maxSize, boolean useCompactIndex) {
    this.directory = directory;
    this.appVersion = appVersion;
    this.journalFile = new File(directory, JOURNAL_FILE);
    this.journalFileTmp = new File(directory, JOURNAL_FILE_TEMP);
    this.journalFileBackup = new File(directory, JOURNAL_FILE_BACKUP);
    this.maxSize = maxSize;
    if (useCompactIndex) {
      this.compactEntries = new CompactHexLruIndex();
      this.lruEntries = null;
    } else {
      this.compactEntries = null;
      this.lruEntries = new LinkedHashMap<>(0, 0.75f, true);
    }
  }

  /**
   * Opens the cache in {@code directory}, creating a cache if none exists there.
   *
   * @param directory a writable directory
   * @param appVersion the application's current version code
   * @param maxSize the maximum number of bytes this cache should use to store
   * @throws IOException if reading or writing the cache directory fails
   */
  public static DiskLruCache open(File directory, int appVersion, long maxSize)
      throws IOException {
    return open(directory, appVersion, maxSize, false);
  }

  /**
   * Opens the cache in {@code directory}, creating a cache if none exists there.
   *
   * @param directory a writable directory
   * @param appVersion the application's current version code
   * @param maxSize the maximum number of bytes this cache should use to store
   * @param useCompactIndex whether to store 64-character lowercase hexadecimal keys in a compact
   *     primitive-array index instead of {@link LinkedHashMap}
   * @throws IOException if reading or writing the cache directory fails
   */
  public static DiskLruCache open(
      File directory, int appVersion, long maxSize, boolean useCompactIndex) throws IOException {
    if (maxSize <= 0) {
      throw new IllegalArgumentException("maxSize <= 0");
    }

    // If a bkp file exists, use it instead.
    File backupFile = new File(directory, JOURNAL_FILE_BACKUP);
    if (backupFile.exists()) {
      File journalFile = new File(directory, JOURNAL_FILE);
      // If journal file also exists just delete backup file.
      if (journalFile.exists()) {
        backupFile.delete();
      } else {
        renameTo(backupFile, journalFile, false);
      }
    }

    // Prefer to pick up where we left off.
    DiskLruCache cache = new DiskLruCache(directory, appVersion, maxSize, useCompactIndex);
    if (cache.journalFile.exists()) {
      try {
        cache.readJournal();
        cache.processJournal();
        return cache;
      } catch (IOException journalIsCorrupt) {
        System.out
            .println("DiskLruCache "
                + directory
                + " is corrupt: "
                + journalIsCorrupt.getMessage()
                + ", removing");
        cache.delete();
      }
    }

    // Create a new empty cache.
    directory.mkdirs();
    cache = new DiskLruCache(directory, appVersion, maxSize, useCompactIndex);
    cache.rebuildJournal();
    return cache;
  }

  /** Returns whether this cache uses the compact primitive-array key index. */
  public boolean isCompactIndexEnabled() {
    return compactEntries != null;
  }

  private void readJournal() throws IOException {
    StrictLineReader reader = new StrictLineReader(new FileInputStream(journalFile), Util.US_ASCII);
    try {
      String magic = reader.readLine();
      String version = reader.readLine();
      String appVersionString = reader.readLine();
      String valueCountString = reader.readLine();
      String blank = reader.readLine();
      if (!MAGIC.equals(magic)
          || !VERSION_1.equals(version)
          || !Integer.toString(appVersion).equals(appVersionString)
          || !VALUE_COUNT.equals(valueCountString)
          || !"".equals(blank)) {
        throw new IOException("unexpected journal header: [" + magic + ", " + version + ", "
            + valueCountString + ", " + blank + "]");
      }

      int lineCount = 0;
      while (true) {
        try {
          readJournalLine(reader.readLine());
          lineCount++;
        } catch (EOFException endOfJournal) {
          break;
        }
      }
      redundantOpCount = lineCount - entryCount();

      // If we ended on a truncated line, rebuild the journal before appending to it.
      if (reader.hasUnterminatedLine()) {
        rebuildJournal();
      } else {
        journalWriter = new BufferedWriter(new OutputStreamWriter(
            new FileOutputStream(journalFile, true), Util.US_ASCII));
      }
    } finally {
      Util.closeQuietly(reader);
    }
  }

  private void readJournalLine(String line) throws IOException {
    int firstSpace = line.indexOf(' ');
    if (firstSpace == -1) {
      throw new IOException("unexpected journal line: " + line);
    }

    int keyBegin = firstSpace + 1;
    int secondSpace = line.indexOf(' ', keyBegin);
    if (compactEntries != null) {
      readCompactJournalLine(line, firstSpace, keyBegin, secondSpace);
      return;
    }

    final String key;
    if (secondSpace == -1) {
      key = line.substring(keyBegin);
      if (firstSpace == REMOVE.length() && line.startsWith(REMOVE)) {
        lruEntries.remove(key);
        return;
      }
    } else {
      key = line.substring(keyBegin, secondSpace);
    }

    Entry entry = lruEntries.get(key);
    if (entry == null) {
      entry = new Entry(key);
      lruEntries.put(key, entry);
    }

    if (secondSpace != -1 && firstSpace == CLEAN.length() && line.startsWith(CLEAN)) {
      String length = line.substring(secondSpace + 1);
      entry.readable = true;
      entry.currentEditor = null;
      entry.setLength(length);
    } else if (secondSpace == -1 && firstSpace == DIRTY.length() && line.startsWith(DIRTY)) {
      entry.currentEditor = new Editor(entry);
    } else if (secondSpace == -1 && firstSpace == READ.length() && line.startsWith(READ)) {
      // This work was already done by calling lruEntries.get().
    } else {
      throw new IOException("unexpected journal line: " + line);
    }
  }

  private void readCompactJournalLine(String line, int firstSpace, int keyBegin, int secondSpace)
      throws IOException {
    int keyEnd = secondSpace == -1 ? line.length() : secondSpace;
    if (secondSpace == -1 && firstSpace == REMOVE.length() && line.startsWith(REMOVE)) {
      compactEntries.removeRange(line, keyBegin, keyEnd);
      return;
    }

    int slot = compactEntries.getOrCreateRange(line, keyBegin, keyEnd);
    if (secondSpace != -1 && firstSpace == CLEAN.length() && line.startsWith(CLEAN)) {
      compactEntries.setReadable(slot, true);
      compactEntries.setEditor(slot, null);
      compactEntries.setLength(slot, parseLength(line, secondSpace + 1));
    } else if (secondSpace == -1 && firstSpace == DIRTY.length() && line.startsWith(DIRTY)) {
      compactEntries.setEditor(slot, new Editor(slot, compactEntries.getKey(slot)));
    } else if (secondSpace == -1 && firstSpace == READ.length() && line.startsWith(READ)) {
      // This work was already done by calling compactEntries.getOrCreateRange().
    } else {
      throw new IOException("unexpected journal line: " + line);
    }
  }

  private static long parseLength(String line, int beginIndex) throws IOException {
    int end = line.length();
    int len = end - beginIndex;
    if (len > 0 && len <= 18) {
      long val = 0L;
      boolean allDigits = true;
      for (int i = beginIndex; i < end; i++) {
        char c = line.charAt(i);
        if (c < '0' || c > '9') {
          allDigits = false;
          break;
        }
        val = val * 10L + (c - '0');
      }
      if (allDigits) {
        return val;
      }
    }
    String raw = line.substring(beginIndex);
    try {
      return Long.parseLong(raw);
    } catch (NumberFormatException e) {
      throw new IOException("unexpected journal line: " + raw, e);
    }
  }

  /**
   * Computes the initial size and collects garbage as a part of opening the
   * cache. Dirty entries are assumed to be inconsistent and will be deleted.
   */
  private void processJournal() throws IOException {
    deleteIfExists(journalFileTmp);
    if (compactEntries != null) {
      int slot = compactEntries.headSlot();
      while (slot != CompactHexLruIndex.NO_SLOT) {
        int nextSlot = compactEntries.nextSlot(slot);
        if (compactEntries.getEditor(slot) == null) {
          size += compactEntries.getLength(slot);
        } else {
          compactEntries.setEditor(slot, null);
          String key = compactEntries.getKey(slot);
          deleteIfExists(getCleanFile(key));
          deleteIfExists(getDirtyFile(key));
          compactEntries.removeSlot(slot);
        }
        slot = nextSlot;
      }
      return;
    }
    for (Iterator<Entry> i = lruEntries.values().iterator(); i.hasNext(); ) {
      Entry entry = i.next();
      if (entry.currentEditor == null) {
        size += entry.length;
      } else {
        entry.currentEditor = null;
        deleteIfExists(entry.getCleanFile());
        deleteIfExists(entry.getDirtyFile());
        i.remove();
      }
    }
  }

  /**
   * Creates a new journal that omits redundant information. This replaces the
   * current journal if it exists.
   */
  private synchronized void rebuildJournal() throws IOException {
    if (journalWriter != null) {
      closeWriter(journalWriter);
    }

    Writer writer = new BufferedWriter(
        new OutputStreamWriter(new FileOutputStream(journalFileTmp), Util.US_ASCII));
    try {
      writer.write(MAGIC);
      writer.write("\n");
      writer.write(VERSION_1);
      writer.write("\n");
      writer.write(Integer.toString(appVersion));
      writer.write("\n");
      writer.write(VALUE_COUNT);
      writer.write("\n");
      writer.write("\n");

      if (compactEntries != null) {
        char[] hexBuf = new char[CompactHexLruIndex.HEX_KEY_LENGTH];
        for (int slot = compactEntries.headSlot();
            slot != CompactHexLruIndex.NO_SLOT;
            slot = compactEntries.nextSlot(slot)) {
          if (compactEntries.getEditor(slot) != null) {
            writer.write(DIRTY);
            writer.write(' ');
            compactEntries.writeKey(writer, slot, hexBuf);
            writer.write('\n');
          } else {
            writer.write(CLEAN);
            writer.write(' ');
            compactEntries.writeKey(writer, slot, hexBuf);
            writer.write(' ');
            writer.write(Long.toString(compactEntries.getLength(slot)));
            writer.write('\n');
          }
        }
      } else {
        for (Entry entry : lruEntries.values()) {
          if (entry.currentEditor != null) {
            writer.write(DIRTY + ' ' + entry.key + '\n');
          } else {
            writer.write(CLEAN + ' ' + entry.key + ' ' + entry.length + '\n');
          }
        }
      }
    } finally {
      closeWriter(writer);
    }

    if (journalFile.exists()) {
      renameTo(journalFile, journalFileBackup, true);
    }
    renameTo(journalFileTmp, journalFile, false);
    journalFileBackup.delete();

    journalWriter = new BufferedWriter(
        new OutputStreamWriter(new FileOutputStream(journalFile, true), Util.US_ASCII));
  }

  private static void deleteIfExists(File file) throws IOException {
    if (file.exists() && !file.delete()) {
      throw new IOException();
    }
  }

  private static void renameTo(File from, File to, boolean deleteDestination) throws IOException {
    if (deleteDestination) {
      deleteIfExists(to);
    }
    if (!from.renameTo(to)) {
      throw new IOException();
    }
  }

  /**
   * Returns a snapshot of the entry named {@code key}, or null if it doesn't
   * exist is not currently readable. If a value is returned, it is moved to
   * the head of the LRU queue.
   */
  public synchronized Value get(String key) throws IOException {
    checkNotClosed();
    final long sequenceNumber;
    final long length;
    final File file;
    if (compactEntries != null) {
      int slot = compactEntries.getSlot(key);
      if (slot == CompactHexLruIndex.NO_SLOT || !compactEntries.isReadable(slot)) {
        return null;
      }
      file = getCleanFile(key);
      sequenceNumber = compactEntries.getSequenceNumber(slot);
      length = compactEntries.getLength(slot);
    } else {
      Entry entry = lruEntries.get(key);
      if (entry == null || !entry.readable) {
        return null;
      }
      file = entry.getCleanFile();
      sequenceNumber = entry.sequenceNumber;
      length = entry.length;
    }

    // A file must have been deleted manually!
    if (!file.exists()) {
      return null;
    }

    redundantOpCount++;
    journalWriter.append(READ);
    journalWriter.append(' ');
    journalWriter.append(key);
    journalWriter.append('\n');
    if (journalRebuildRequired()) {
      executorService.submit(cleanupCallable);
    }

    return new Value(key, sequenceNumber, length);
  }

  /**
   * Returns an editor for the entry named {@code key}, or null if another
   * edit is in progress.
   */
  public Editor edit(String key) throws IOException {
    return edit(key, ANY_SEQUENCE_NUMBER);
  }

  private synchronized Editor edit(String key, long expectedSequenceNumber) throws IOException {
    checkNotClosed();
    final Editor editor;
    if (compactEntries != null) {
      int slot = compactEntries.getSlot(key);
      if (expectedSequenceNumber != ANY_SEQUENCE_NUMBER
          && (slot == CompactHexLruIndex.NO_SLOT
              || compactEntries.getSequenceNumber(slot) != expectedSequenceNumber)) {
        return null; // Value is stale.
      }
      if (slot == CompactHexLruIndex.NO_SLOT) {
        slot = compactEntries.getOrCreate(key);
      } else if (compactEntries.getEditor(slot) != null) {
        return null; // Another edit is in progress.
      }
      editor = new Editor(slot, key);
      compactEntries.setEditor(slot, editor);
    } else {
      Entry entry = lruEntries.get(key);
      if (expectedSequenceNumber != ANY_SEQUENCE_NUMBER
          && (entry == null || entry.sequenceNumber != expectedSequenceNumber)) {
        return null; // Value is stale.
      }
      if (entry == null) {
        entry = new Entry(key);
        lruEntries.put(key, entry);
      } else if (entry.currentEditor != null) {
        return null; // Another edit is in progress.
      }
      editor = new Editor(entry);
      entry.currentEditor = editor;
    }

    // Flush the journal before creating files to prevent file leaks.
    journalWriter.append(DIRTY);
    journalWriter.append(' ');
    journalWriter.append(key);
    journalWriter.append('\n');
    flushWriter(journalWriter);
    return editor;
  }

  /** Returns the directory where this cache stores its data. */
  public File getDirectory() {
    return directory;
  }

  /**
   * Returns the maximum number of bytes that this cache should use to store
   * its data.
   */
  public synchronized long getMaxSize() {
    return maxSize;
  }

  /**
   * Changes the maximum number of bytes the cache can store and queues a job
   * to trim the existing store, if necessary.
   */
  public synchronized void setMaxSize(long maxSize) {
    this.maxSize = maxSize;
    executorService.submit(cleanupCallable);
  }

  /**
   * Returns the number of bytes currently being used to store the values in
   * this cache. This may be greater than the max size if a background
   * deletion is pending.
   */
  public synchronized long size() {
    return size;
  }

  private synchronized void completeEdit(Editor editor, boolean success) throws IOException {
    final Entry entry = editor.entry;
    final int slot = editor.slot;
    final String key;
    final boolean wasReadable;
    final File dirty;
    if (compactEntries != null) {
      if (compactEntries.getEditor(slot) != editor) {
        throw new IllegalStateException();
      }
      key = editor.key;
      wasReadable = compactEntries.isReadable(slot);
      dirty = getDirtyFile(key);
    } else {
      if (entry.currentEditor != editor) {
        throw new IllegalStateException();
      }
      key = entry.key;
      wasReadable = entry.readable;
      dirty = entry.getDirtyFile();
    }

    // If this edit is creating the entry for the first time, it must have a value.
    if (success && !wasReadable) {
      if (!editor.written) {
        editor.abort();
        throw new IllegalStateException("Newly created entry didn't create value");
      }
      if (!dirty.exists()) {
        editor.abort();
        return;
      }
    }

    if (success) {
      if (dirty.exists()) {
        File clean = compactEntries != null ? getCleanFile(key) : entry.getCleanFile();
        dirty.renameTo(clean);
        long oldLength = compactEntries != null ? compactEntries.getLength(slot) : entry.length;
        long newLength = clean.length();
        if (compactEntries != null) {
          compactEntries.setLength(slot, newLength);
        } else {
          entry.length = newLength;
        }
        size = size - oldLength + newLength;
      }
    } else {
      deleteIfExists(dirty);
    }

    redundantOpCount++;
    if (compactEntries != null) {
      compactEntries.setEditor(slot, null);
    } else {
      entry.currentEditor = null;
    }
    if (wasReadable || success) {
      long entryLength;
      if (compactEntries != null) {
        compactEntries.setReadable(slot, true);
        entryLength = compactEntries.getLength(slot);
      } else {
        entry.readable = true;
        entryLength = entry.length;
      }
      journalWriter.append(CLEAN);
      journalWriter.append(' ');
      journalWriter.append(key);
      journalWriter.append(' ');
      journalWriter.append(Long.toString(entryLength));
      journalWriter.append('\n');

      if (success) {
        if (compactEntries != null) {
          compactEntries.setSequenceNumber(slot, nextSequenceNumber++);
        } else {
          entry.sequenceNumber = nextSequenceNumber++;
        }
      }
    } else {
      if (compactEntries != null) {
        compactEntries.removeSlot(slot);
      } else {
        lruEntries.remove(key);
      }
      journalWriter.append(REMOVE);
      journalWriter.append(' ');
      journalWriter.append(key);
      journalWriter.append('\n');
    }
    flushWriter(journalWriter);

    if (size > maxSize || journalRebuildRequired()) {
      executorService.submit(cleanupCallable);
    }
  }

  private int entryCount() {
    return compactEntries != null ? compactEntries.size() : lruEntries.size();
  }

  /**
   * We only rebuild the journal when it will halve the size of the journal
   * and eliminate at least 2000 ops.
   */
  private boolean journalRebuildRequired() {
    final int redundantOpCompactThreshold = 2000;
    return redundantOpCount >= redundantOpCompactThreshold //
        && redundantOpCount >= entryCount();
  }

  /**
   * Drops the entry for {@code key} if it exists and can be removed. Entries
   * actively being edited cannot be removed.
   *
   * @return true if an entry was removed.
   */
  public synchronized boolean remove(String key) throws IOException {
    checkNotClosed();
    final int slot;
    final Entry entry;
    final File file;
    if (compactEntries != null) {
      slot = compactEntries.getSlot(key);
      if (slot == CompactHexLruIndex.NO_SLOT || compactEntries.getEditor(slot) != null) {
        return false;
      }
      entry = null;
      file = getCleanFile(key);
    } else {
      slot = CompactHexLruIndex.NO_SLOT;
      entry = lruEntries.get(key);
      if (entry == null || entry.currentEditor != null) {
        return false;
      }
      file = entry.getCleanFile();
    }

    if (file.exists() && !file.delete()) {
      throw new IOException("failed to delete " + file);
    }
    if (compactEntries != null) {
      size -= compactEntries.getLength(slot);
      compactEntries.setLength(slot, 0);
    } else {
      size -= entry.length;
      entry.length = 0;
    }

    redundantOpCount++;
    journalWriter.append(REMOVE);
    journalWriter.append(' ');
    journalWriter.append(key);
    journalWriter.append('\n');

    if (compactEntries != null) {
      compactEntries.removeSlot(slot);
    } else {
      lruEntries.remove(key);
    }

    if (journalRebuildRequired()) {
      executorService.submit(cleanupCallable);
    }

    return true;
  }

  /** Returns true if this cache has been closed. */
  public synchronized boolean isClosed() {
    return journalWriter == null;
  }

  private void checkNotClosed() {
    if (journalWriter == null) {
      throw new IllegalStateException("cache is closed");
    }
  }

  /** Force buffered operations to the filesystem. */
  public synchronized void flush() throws IOException {
    checkNotClosed();
    trimToSize();
    flushWriter(journalWriter);
  }

  /** Closes this cache. Stored values will remain on the filesystem. */
  public synchronized void close() throws IOException {
    if (journalWriter == null) {
      return; // Already closed.
    }
    if (compactEntries != null) {
      for (Editor editor : compactEntries.snapshotActiveEditors()) {
        editor.abort();
      }
    } else {
      for (Entry entry : new ArrayList<Entry>(lruEntries.values())) {
        if (entry.currentEditor != null) {
          entry.currentEditor.abort();
        }
      }
    }
    trimToSize();
    closeWriter(journalWriter);
    journalWriter = null;
  }

  private void trimToSize() throws IOException {
    while (size > maxSize) {
      if (compactEntries != null) {
        int head = compactEntries.headSlot();
        if (head == CompactHexLruIndex.NO_SLOT) {
          break;
        }
        remove(compactEntries.getKey(head));
      } else {
        Map.Entry<String, Entry> toEvict = lruEntries.entrySet().iterator().next();
        remove(toEvict.getKey());
      }
    }
  }

  private File getCleanFile(String key) {
    return new File(directory, key + ".0");
  }

  private File getDirtyFile(String key) {
    return new File(directory, key + ".0.tmp");
  }

  /**
   * Closes the cache and deletes all of its stored values. This will delete
   * all files in the cache directory including files that weren't created by
   * the cache.
   */
  public void delete() throws IOException {
    close();
    Util.deleteContents(directory);
  }

  private static String inputStreamToString(InputStream in) throws IOException {
    return Util.readFully(new InputStreamReader(in, Util.UTF_8));
  }

  /**
   * Closes the writer while whitelisting with StrictMode if necessary.
   *
   * <p>Analogous to b/71520172.
   */
  @TargetApi(VERSION_CODES.O)
  private static void closeWriter(Writer writer) throws IOException {
    // If API is less than 26, we don't need to whitelist with StrictMode.
    if (VERSION.SDK_INT < VERSION_CODES.O) {
      writer.close();
      return;
    }

    StrictMode.ThreadPolicy oldPolicy = StrictMode.getThreadPolicy();
    StrictMode.ThreadPolicy unbufferedIoPolicy =
        new StrictMode.ThreadPolicy.Builder(oldPolicy).permitUnbufferedIo().build();
    StrictMode.setThreadPolicy(unbufferedIoPolicy);
    try {
      writer.close();
    } finally {
      StrictMode.setThreadPolicy(oldPolicy);
    }
  }

  /**
   * Flushes the writer while whitelisting with StrictMode if necessary.
   *
   * <p>See b/71520172.
   */
  @TargetApi(VERSION_CODES.O)
  private static void flushWriter(Writer writer) throws IOException {
    // If API is less than 26, we don't need to whitelist with StrictMode.
    if (VERSION.SDK_INT < VERSION_CODES.O) {
      writer.flush();
      return;
    }

    StrictMode.ThreadPolicy oldPolicy = StrictMode.getThreadPolicy();
    StrictMode.ThreadPolicy unbufferedIoPolicy =
        new StrictMode.ThreadPolicy.Builder(oldPolicy).permitUnbufferedIo().build();
    StrictMode.setThreadPolicy(unbufferedIoPolicy);
    try {
      writer.flush();
    } finally {
      StrictMode.setThreadPolicy(oldPolicy);
    }
  }

  /** A snapshot of the value for an entry. */
  public final class Value {
    private final String key;
    private final long sequenceNumber;
    private final long length;

    private Value(String key, long sequenceNumber, long length) {
      this.key = key;
      this.sequenceNumber = sequenceNumber;
      this.length = length;
    }

    /**
     * Returns an editor for this snapshot's entry, or null if either the
     * entry has changed since this snapshot was created or if another edit
     * is in progress.
     */
    public Editor edit() throws IOException {
      return DiskLruCache.this.edit(key, sequenceNumber);
    }

    public File getFile() {
      return new File(directory, key + ".0");
    }

    /** Returns the string value. */
    public String getString() throws IOException {
      InputStream is = new FileInputStream(getFile());
      return inputStreamToString(is);
    }

    /** Returns the byte length of the value. */
    public long getLength() {
      return length;
    }
  }

  /** Edits the value for an entry. */
  public final class Editor {
    private final Entry entry;
    private final int slot;
    private final String key;
    private boolean written;
    private boolean committed;

    private Editor(Entry entry) {
      this.entry = entry;
      this.slot = CompactHexLruIndex.NO_SLOT;
      this.key = null;
    }

    private Editor(int slot, String key) {
      this.entry = null;
      this.slot = slot;
      this.key = key;
    }

    /**
     * Returns an unbuffered input stream to read the last committed value,
     * or null if no value has been committed.
     */
    private InputStream newInputStream() throws IOException {
      synchronized (DiskLruCache.this) {
        if (!isCurrentEditor()) {
          throw new IllegalStateException();
        }
        if (!isEntryReadable()) {
          return null;
        }
        try {
          File cleanFile = entry != null ? entry.getCleanFile() : getCleanFile(key);
          return new FileInputStream(cleanFile);
        } catch (FileNotFoundException e) {
          return null;
        }
      }
    }

    /**
     * Returns the last committed value as a string, or null if no value
     * has been committed.
     */
    public String getString() throws IOException {
      InputStream in = newInputStream();
      return in != null ? inputStreamToString(in) : null;
    }

    public File getFile() throws IOException {
      synchronized (DiskLruCache.this) {
        if (!isCurrentEditor()) {
          throw new IllegalStateException();
        }
        if (!isEntryReadable()) {
          written = true;
        }
        File dirtyFile = entry != null ? entry.getDirtyFile() : getDirtyFile(key);
        directory.mkdirs();
        return dirtyFile;
      }
    }

    private boolean isCurrentEditor() {
      return entry != null ? entry.currentEditor == this : compactEntries.getEditor(slot) == this;
    }

    private boolean isEntryReadable() {
      return entry != null ? entry.readable : compactEntries.isReadable(slot);
    }

    /** Sets the value to {@code value}. */
    public void set(String value) throws IOException {
      Writer writer = null;
      try {
        OutputStream os = new FileOutputStream(getFile());
        writer = new OutputStreamWriter(os, Util.UTF_8);
        writer.write(value);
      } finally {
        Util.closeQuietly(writer);
      }
    }

    /**
     * Commits this edit so it is visible to readers.  This releases the
     * edit lock so another edit may be started on the same key.
     */
    public void commit() throws IOException {
      // The object using this Editor must catch and handle any errors
      // during the write. If there is an error and they call commit
      // anyway, we will assume whatever they managed to write was valid.
      // Normally they should call abort.
      completeEdit(this, true);
      committed = true;
    }

    /**
     * Aborts this edit. This releases the edit lock so another edit may be
     * started on the same key.
     */
    public void abort() throws IOException {
      completeEdit(this, false);
    }

    public void abortUnlessCommitted() {
      if (!committed) {
        try {
          abort();
        } catch (IOException ignored) {
        }
      }
    }
  }

  private final class Entry {
    private final String key;

    /** Length of this entry's file. */
    private long length;

    /** True if this entry has ever been published. */
    private boolean readable;

    /** The ongoing edit or null if this entry is not being edited. */
    private Editor currentEditor;

    /** The sequence number of the most recently committed edit to this entry. */
    private long sequenceNumber;

    private Entry(String key) {
      Objects.requireNonNull(key, "key");
      this.key = key;
    }

    /** Set length using a decimal number like "10123". */
    private void setLength(String string) throws IOException {
      try {
        length = Long.parseLong(string);
      } catch (NumberFormatException e) {
        throw invalidLength(string);
      }
    }

    private IOException invalidLength(String string) throws IOException {
      throw new IOException("unexpected journal line: " + string);
    }

    public File getCleanFile() {
      return new File(directory, key + ".0");
    }

    public File getDirtyFile() {
      return new File(directory, key + ".0.tmp");
    }
  }

  /**
   * A {@link java.util.concurrent.ThreadFactory} that builds a thread with a specific thread name
   * and with minimum priority.
   */
  private static final class DiskLruCacheThreadFactory implements ThreadFactory {
    @Override
    public synchronized Thread newThread(Runnable runnable) {
      Thread result = new Thread(runnable, "glide-disk-lru-cache-thread");
      result.setPriority(Thread.MIN_PRIORITY);
      return result;
    }
  }
}
