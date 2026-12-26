package com.bumptech.glide.disklrucache;

import android.annotation.SuppressLint;
import androidx.annotation.Nullable;
import java.io.IOException;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

/**
 * Compact primitive-array-backed access-order LRU index for {@link DiskLruCache}.
 *
 * <p>Stores canonical 64-character lowercase hexadecimal keys (256-bit SHA-256 digests emitted by
 * Glide's {@code SafeKeyGenerator}) as four {@code long} words in parallel primitive arrays with an
 * open-addressed linear-probing hash table (backward-shift deletion, zero tombstones) and an
 * intrusive doubly-linked LRU list. Arbitrary non-canonical keys fall back transparently to a
 * lazily allocated map while participating in the same global LRU list.
 *
 * <p>Callers must hold {@link DiskLruCache}'s monitor when invoking any method on this class.
 */
@SuppressLint("UseSparseArrays")
final class CompactHexLruIndex {
  static final int NO_SLOT = -1;
  static final int HEX_KEY_LENGTH = 64;

  private static final int WORDS_PER_KEY = 4;
  private static final int MAX_SLOT_CAPACITY = Integer.MAX_VALUE >>> 2;
  private static final int INITIAL_SLOT_CAPACITY = 16;
  private static final int INITIAL_TABLE_CAPACITY = 32;

  private static final byte FLAG_OCCUPIED = 1;
  private static final byte FLAG_READABLE = 1 << 1;
  private static final byte FLAG_HEX_KEY = 1 << 2;
  private static final byte FLAG_LARGE_LENGTH = 1 << 3;
  private static final byte FLAG_LARGE_SEQUENCE = 1 << 4;

  private static final int[] EMPTY_INTS = new int[0];
  private static final long[] EMPTY_LONGS = new long[0];
  private static final byte[] EMPTY_BYTES = new byte[0];
  private static final String HEX_DIGITS = "0123456789abcdef";

  private long[] keyWords = EMPTY_LONGS;
  private int[] lengths = EMPTY_INTS;
  private int[] sequenceNumbers;
  private int[] prev = EMPTY_INTS;
  private int[] next = EMPTY_INTS;
  private byte[] flags = EMPTY_BYTES;
  private int[] table = EMPTY_INTS;

  private final long[] parsedWords = new long[WORDS_PER_KEY];

  private int size;
  private int allocatedSlots;
  private int freeHead = NO_SLOT;
  private int lruHead = NO_SLOT;
  private int lruTail = NO_SLOT;

  private HashMap<Integer, String> nonHexKeys;
  private HashMap<Integer, Long> largeLengths;
  private HashMap<Integer, Long> largeSequenceNumbers;
  private HashMap<Integer, DiskLruCache.Editor> activeEditors;

  int size() {
    return size;
  }

  int slotCapacity() {
    return lengths.length;
  }

  int headSlot() {
    return lruHead;
  }

  int nextSlot(int slot) {
    return next[slot];
  }

  boolean isReadable(int slot) {
    return (flags[slot] & FLAG_READABLE) != 0;
  }

  void setReadable(int slot, boolean readable) {
    if (readable) {
      flags[slot] = (byte) (flags[slot] | FLAG_READABLE);
    } else {
      flags[slot] = (byte) (flags[slot] & ~FLAG_READABLE);
    }
  }

  long getLength(int slot) {
    if ((flags[slot] & FLAG_LARGE_LENGTH) != 0) {
      Long large = largeLengths != null ? largeLengths.get(slot) : null;
      if (large == null) {
        throw new IllegalStateException("Missing large length for slot " + slot);
      }
      return large;
    }
    return lengths[slot] & 0xFFFFFFFFL;
  }

  void setLength(int slot, long length) {
    if ((length & ~0xFFFFFFFFL) == 0L) {
      lengths[slot] = (int) length;
      if ((flags[slot] & FLAG_LARGE_LENGTH) != 0) {
        flags[slot] = (byte) (flags[slot] & ~FLAG_LARGE_LENGTH);
        if (largeLengths != null) {
          largeLengths.remove(slot);
        }
      }
    } else {
      lengths[slot] = 0;
      if (largeLengths == null) {
        largeLengths = new HashMap<>(4);
      }
      largeLengths.put(slot, length);
      flags[slot] = (byte) (flags[slot] | FLAG_LARGE_LENGTH);
    }
  }

  long getSequenceNumber(int slot) {
    if ((flags[slot] & FLAG_LARGE_SEQUENCE) != 0) {
      Long large = largeSequenceNumbers != null ? largeSequenceNumbers.get(slot) : null;
      if (large == null) {
        throw new IllegalStateException("Missing large sequence number for slot " + slot);
      }
      return large;
    }
    return sequenceNumbers == null ? 0L : sequenceNumbers[slot] & 0xFFFFFFFFL;
  }

  void setSequenceNumber(int slot, long sequenceNumber) {
    if (sequenceNumber == 0L
        && sequenceNumbers == null
        && (flags[slot] & FLAG_LARGE_SEQUENCE) == 0) {
      return;
    }
    if ((sequenceNumber & ~0xFFFFFFFFL) == 0L) {
      if (sequenceNumbers == null) {
        sequenceNumbers = new int[slotCapacity()];
      }
      sequenceNumbers[slot] = (int) sequenceNumber;
      if ((flags[slot] & FLAG_LARGE_SEQUENCE) != 0) {
        flags[slot] = (byte) (flags[slot] & ~FLAG_LARGE_SEQUENCE);
        if (largeSequenceNumbers != null) {
          largeSequenceNumbers.remove(slot);
        }
      }
    } else {
      if (sequenceNumbers != null) {
        sequenceNumbers[slot] = 0;
      }
      if (largeSequenceNumbers == null) {
        largeSequenceNumbers = new HashMap<>(4);
      }
      largeSequenceNumbers.put(slot, sequenceNumber);
      flags[slot] = (byte) (flags[slot] | FLAG_LARGE_SEQUENCE);
    }
  }

  @Nullable
  DiskLruCache.Editor getEditor(int slot) {
    return activeEditors == null ? null : activeEditors.get(slot);
  }

  void setEditor(int slot, @Nullable DiskLruCache.Editor editor) {
    if (editor == null) {
      if (activeEditors != null) {
        activeEditors.remove(slot);
      }
      return;
    }
    if (activeEditors == null) {
      activeEditors = new HashMap<>(4);
    }
    activeEditors.put(slot, editor);
  }

  List<DiskLruCache.Editor> snapshotActiveEditors() {
    if (activeEditors == null || activeEditors.isEmpty()) {
      return Collections.emptyList();
    }
    List<DiskLruCache.Editor> editors = new ArrayList<>(activeEditors.size());
    for (int slot = lruHead; slot != NO_SLOT; slot = next[slot]) {
      DiskLruCache.Editor editor = activeEditors.get(slot);
      if (editor != null) {
        editors.add(editor);
      }
    }
    return Collections.unmodifiableList(editors);
  }

  String getKey(int slot) {
    if ((flags[slot] & FLAG_HEX_KEY) != 0) {
      char[] chars = new char[HEX_KEY_LENGTH];
      formatHexKey(slot, chars);
      return new String(chars);
    }
    String key = nonHexKeys != null ? nonHexKeys.get(slot) : null;
    if (key == null) {
      throw new IllegalStateException("Missing non-hex key for slot " + slot);
    }
    return key;
  }

  void writeKey(Writer writer, int slot, char[] hexBuf) throws IOException {
    if ((flags[slot] & FLAG_HEX_KEY) != 0) {
      formatHexKey(slot, hexBuf);
      writer.write(hexBuf, 0, HEX_KEY_LENGTH);
    } else {
      writer.write(getKey(slot));
    }
  }

  int getSlot(String key) {
    if (key == null || size == 0) {
      return NO_SLOT;
    }
    int slot;
    if (parseHexKey(key, 0, key.length())) {
      slot = findHexSlot(parsedWords[0], parsedWords[1], parsedWords[2], parsedWords[3]);
    } else {
      slot = findNonHexSlot(key);
    }
    if (slot != NO_SLOT) {
      moveToTail(slot);
    }
    return slot;
  }

  int getOrCreate(String key) {
    Objects.requireNonNull(key, "key");
    if (parseHexKey(key, 0, key.length())) {
      return getOrCreateHex(parsedWords[0], parsedWords[1], parsedWords[2], parsedWords[3]);
    }
    return getOrCreateNonHex(key);
  }

  int getOrCreateRange(String line, int start, int end) {
    if (parseHexKey(line, start, end)) {
      return getOrCreateHex(parsedWords[0], parsedWords[1], parsedWords[2], parsedWords[3]);
    }
    return getOrCreateNonHex(line.substring(start, end));
  }

  void removeRange(String line, int start, int end) {
    if (size == 0) {
      return;
    }
    int slot;
    if (parseHexKey(line, start, end)) {
      slot = findHexSlot(parsedWords[0], parsedWords[1], parsedWords[2], parsedWords[3]);
    } else {
      slot = findNonHexSlot(line.substring(start, end));
    }
    if (slot != NO_SLOT) {
      removeSlot(slot);
    }
  }

  void removeSlot(int slot) {
    if (slot < 0 || slot >= flags.length || (flags[slot] & FLAG_OCCUPIED) == 0) {
      return;
    }
    removeFromTable(slot);
    unlinkLru(slot);

    byte slotFlags = flags[slot];
    if ((slotFlags & FLAG_HEX_KEY) == 0 && nonHexKeys != null) {
      nonHexKeys.remove(slot);
    }
    if ((slotFlags & FLAG_LARGE_LENGTH) != 0 && largeLengths != null) {
      largeLengths.remove(slot);
    }
    if ((slotFlags & FLAG_LARGE_SEQUENCE) != 0 && largeSequenceNumbers != null) {
      largeSequenceNumbers.remove(slot);
    }
    if (activeEditors != null) {
      activeEditors.remove(slot);
    }

    flags[slot] = 0;
    lengths[slot] = 0;
    if (sequenceNumbers != null) {
      sequenceNumbers[slot] = 0;
    }
    int base = slot << 2;
    keyWords[base] = 0L;
    keyWords[base + 1] = 0L;
    keyWords[base + 2] = 0L;
    keyWords[base + 3] = 0L;

    next[slot] = freeHead;
    prev[slot] = NO_SLOT;
    freeHead = slot;
    size--;
  }

  private int getOrCreateHex(long w0, long w1, long w2, long w3) {
    int existing = findHexSlot(w0, w1, w2, w3);
    if (existing != NO_SLOT) {
      moveToTail(existing);
      return existing;
    }
    int slot = allocateSlot();
    flags[slot] = (byte) (FLAG_OCCUPIED | FLAG_HEX_KEY);
    int base = slot << 2;
    keyWords[base] = w0;
    keyWords[base + 1] = w1;
    keyWords[base + 2] = w2;
    keyWords[base + 3] = w3;
    lengths[slot] = 0;
    if (sequenceNumbers != null) {
      sequenceNumbers[slot] = 0;
    }
    insertIntoTable(slot, hashHexWords(w0, w1, w2, w3));
    appendToTail(slot);
    size++;
    return slot;
  }

  private int getOrCreateNonHex(String key) {
    int existing = findNonHexSlot(key);
    if (existing != NO_SLOT) {
      moveToTail(existing);
      return existing;
    }
    int slot = allocateSlot();
    int keyHash = key.hashCode();
    flags[slot] = FLAG_OCCUPIED;
    int base = slot << 2;
    keyWords[base] = keyHash;
    keyWords[base + 1] = 0L;
    keyWords[base + 2] = 0L;
    keyWords[base + 3] = 0L;
    lengths[slot] = 0;
    if (sequenceNumbers != null) {
      sequenceNumbers[slot] = 0;
    }
    if (nonHexKeys == null) {
      nonHexKeys = new HashMap<>(4);
    }
    nonHexKeys.put(slot, key);
    insertIntoTable(slot, mixHash(keyHash));
    appendToTail(slot);
    size++;
    return slot;
  }

  private int findHexSlot(long w0, long w1, long w2, long w3) {
    if (table.length == 0) {
      return NO_SLOT;
    }
    int mask = table.length - 1;
    int pos = hashHexWords(w0, w1, w2, w3) & mask;
    while (true) {
      int slot = table[pos];
      if (slot == NO_SLOT) {
        return NO_SLOT;
      }
      if ((flags[slot] & FLAG_HEX_KEY) != 0) {
        int base = slot << 2;
        if (keyWords[base] == w0
            && keyWords[base + 1] == w1
            && keyWords[base + 2] == w2
            && keyWords[base + 3] == w3) {
          return slot;
        }
      }
      pos = (pos + 1) & mask;
    }
  }

  private int findNonHexSlot(String key) {
    if (table.length == 0 || nonHexKeys == null || nonHexKeys.isEmpty()) {
      return NO_SLOT;
    }
    int keyHash = key.hashCode();
    int mask = table.length - 1;
    int pos = mixHash(keyHash) & mask;
    while (true) {
      int slot = table[pos];
      if (slot == NO_SLOT) {
        return NO_SLOT;
      }
      if ((flags[slot] & FLAG_HEX_KEY) == 0
          && (int) keyWords[slot << 2] == keyHash
          && key.equals(nonHexKeys.get(slot))) {
        return slot;
      }
      pos = (pos + 1) & mask;
    }
  }

  private int allocateSlot() {
    ensureTableCapacity(size + 1);
    if (freeHead != NO_SLOT) {
      int slot = freeHead;
      freeHead = next[slot];
      return slot;
    }
    if (allocatedSlots == lengths.length) {
      growSlotArrays();
    }
    return allocatedSlots++;
  }

  private void growSlotArrays() {
    int oldCap = lengths.length;
    int newCap = oldCap == 0 ? INITIAL_SLOT_CAPACITY : oldCap + (oldCap >>> 1);
    if (newCap <= oldCap || newCap > MAX_SLOT_CAPACITY) {
      throw new IllegalStateException("CompactHexLruIndex slot capacity overflow");
    }
    keyWords = Arrays.copyOf(keyWords, newCap << 2);
    lengths = Arrays.copyOf(lengths, newCap);
    prev = Arrays.copyOf(prev, newCap);
    next = Arrays.copyOf(next, newCap);
    flags = Arrays.copyOf(flags, newCap);
    if (sequenceNumbers != null) {
      sequenceNumbers = Arrays.copyOf(sequenceNumbers, newCap);
    }
  }

  private void ensureTableCapacity(int minSize) {
    if (table.length == 0) {
      table = new int[INITIAL_TABLE_CAPACITY];
      Arrays.fill(table, NO_SLOT);
      return;
    }
    if ((long) minSize * 10L <= (long) table.length * 7L) {
      return;
    }
    int newCap = table.length << 1;
    if (newCap <= 0) {
      throw new IllegalStateException("CompactHexLruIndex table capacity overflow");
    }
    rehash(newCap);
  }

  private void rehash(int newCap) {
    int[] newTable = new int[newCap];
    Arrays.fill(newTable, NO_SLOT);
    int mask = newCap - 1;
    for (int slot = lruHead; slot != NO_SLOT; slot = next[slot]) {
      int pos = slotHash(slot) & mask;
      while (newTable[pos] != NO_SLOT) {
        pos = (pos + 1) & mask;
      }
      newTable[pos] = slot;
    }
    table = newTable;
  }

  private void insertIntoTable(int slot, int hash) {
    int mask = table.length - 1;
    int pos = hash & mask;
    while (table[pos] != NO_SLOT) {
      pos = (pos + 1) & mask;
    }
    table[pos] = slot;
  }

  private void removeFromTable(int slot) {
    int mask = table.length - 1;
    int pos = slotHash(slot) & mask;
    while (true) {
      int entry = table[pos];
      if (entry == NO_SLOT) {
        throw new IllegalStateException("Slot not found in hash table: " + slot);
      }
      if (entry == slot) {
        break;
      }
      pos = (pos + 1) & mask;
    }
    int hole = pos;
    int curr = (hole + 1) & mask;
    while (true) {
      int candidate = table[curr];
      if (candidate == NO_SLOT) {
        table[hole] = NO_SLOT;
        return;
      }
      int ideal = slotHash(candidate) & mask;
      int holeDist = (hole - ideal) & mask;
      int currDist = (curr - ideal) & mask;
      if (holeDist < currDist) {
        table[hole] = candidate;
        hole = curr;
      }
      curr = (curr + 1) & mask;
    }
  }

  private int slotHash(int slot) {
    int base = slot << 2;
    if ((flags[slot] & FLAG_HEX_KEY) != 0) {
      return hashHexWords(
          keyWords[base], keyWords[base + 1], keyWords[base + 2], keyWords[base + 3]);
    }
    return mixHash((int) keyWords[base]);
  }

  private void appendToTail(int slot) {
    prev[slot] = lruTail;
    next[slot] = NO_SLOT;
    if (lruTail == NO_SLOT) {
      lruHead = slot;
    } else {
      next[lruTail] = slot;
    }
    lruTail = slot;
  }

  private void unlinkLru(int slot) {
    int p = prev[slot];
    int n = next[slot];
    if (p == NO_SLOT) {
      lruHead = n;
    } else {
      next[p] = n;
    }
    if (n == NO_SLOT) {
      lruTail = p;
    } else {
      prev[n] = p;
    }
    prev[slot] = NO_SLOT;
    next[slot] = NO_SLOT;
  }

  private void moveToTail(int slot) {
    if (slot == lruTail) {
      return;
    }
    unlinkLru(slot);
    appendToTail(slot);
  }

  private boolean parseHexKey(String s, int start, int end) {
    if (end - start != HEX_KEY_LENGTH) {
      return false;
    }
    for (int wordIdx = 0; wordIdx < WORDS_PER_KEY; wordIdx++) {
      int wordStart = start + (wordIdx << 4);
      long word = 0L;
      for (int i = 0; i < 16; i++) {
        int digit = hexDigit(s.charAt(wordStart + i));
        if (digit < 0) {
          return false;
        }
        word = (word << 4) | digit;
      }
      parsedWords[wordIdx] = word;
    }
    return true;
  }

  private void formatHexKey(int slot, char[] out) {
    int base = slot << 2;
    writeHexWord(out, 0, keyWords[base]);
    writeHexWord(out, 16, keyWords[base + 1]);
    writeHexWord(out, 32, keyWords[base + 2]);
    writeHexWord(out, 48, keyWords[base + 3]);
  }

  private static void writeHexWord(char[] out, int offset, long word) {
    for (int i = 15; i >= 0; i--) {
      out[offset + i] = HEX_DIGITS.charAt((int) (word & 0xFL));
      word >>>= 4;
    }
  }

  private static int hexDigit(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
    }
    return -1;
  }

  private static int hashHexWords(long w0, long w1, long w2, long w3) {
    long h = w0;
    h = h * 31L + w1;
    h = h * 31L + w2;
    h = h * 31L + w3;
    long folded = h ^ (h >>> 32);
    return mixHash((int) folded);
  }

  private static int mixHash(int h) {
    h ^= h >>> 16;
    h *= 0x85ebca6b;
    h ^= h >>> 13;
    h *= 0xc2b2ae35;
    h ^= h >>> 16;
    return h;
  }
}
