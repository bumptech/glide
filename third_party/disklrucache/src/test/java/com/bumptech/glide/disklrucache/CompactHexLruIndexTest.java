package com.bumptech.glide.disklrucache;

import static com.bumptech.glide.disklrucache.DiskLruCache.JOURNAL_FILE;
import static com.bumptech.glide.disklrucache.DiskLruCache.MAGIC;
import static com.bumptech.glide.disklrucache.DiskLruCache.VERSION_1;
import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertThrows;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

/** Unit tests for {@link CompactHexLruIndex} and compact {@link DiskLruCache} mode. */
@RunWith(JUnit4.class)
public final class CompactHexLruIndexTest {
  private static final int APP_VERSION = 1;
  private static final String HEX_DIGITS = "0123456789abcdef";

  @Rule public TemporaryFolder tempDir = new TemporaryFolder();

  @Test
  public void openDefaultDisablesCompactIndexAndOpenCompactEnablesIt() throws Exception {
    File legacyDir = tempDir.newFolder("legacy");
    File compactDir = tempDir.newFolder("compact");

    try (DiskLruCache legacy = DiskLruCache.open(legacyDir, APP_VERSION, 1024);
        DiskLruCache compact = DiskLruCache.open(compactDir, APP_VERSION, 1024, true)) {
      assertThat(legacy.isCompactIndexEnabled()).isFalse();
      assertThat(compact.isCompactIndexEnabled()).isTrue();
    }
  }

  @Test
  public void openCompactAfterCorruptJournalPreservesCompactMode() throws Exception {
    File dir = tempDir.newFolder("corrupt");
    File journal = new File(dir, JOURNAL_FILE);
    try (BufferedWriter writer =
        new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(journal), StandardCharsets.UTF_8))) {
      writer.write("INVALID HEADER\n");
    }

    try (DiskLruCache cache = DiskLruCache.open(dir, APP_VERSION, 1024, true)) {
      assertThat(cache.isCompactIndexEnabled()).isTrue();
      String key = sha256Hex("after-corrupt");
      writeValue(cache, key, "ok");
      assertThat(cache.get(key).getString()).isEqualTo("ok");
    }
  }

  @Test
  public void nullKeysMatchLegacySemantics() throws Exception {
    File dir = tempDir.newFolder("nullkeys");
    try (DiskLruCache cache = DiskLruCache.open(dir, APP_VERSION, 1024, true)) {
      assertThat(cache.get(null)).isNull();
      assertThat(cache.remove(null)).isFalse();
      assertThrows(NullPointerException.class, () -> cache.edit(null));
    }
  }

  @Test
  public void sha256Journal6000EntriesMatchesLegacySizeEvictionAndRebuild() throws Exception {
    int entryCount = 6000;
    File legacyDir = tempDir.newFolder("legacy6k");
    File compactDir = tempDir.newFolder("compact6k");
    String[] keys = new String[entryCount];
    for (int i = 0; i < entryCount; i++) {
      keys[i] = sha256Hex("https://example.com/img/" + i);
    }

    writeSyntheticJournal(legacyDir, keys, 100);
    writeSyntheticJournal(compactDir, keys, 100);

    // Create actual files for a subset of entries we will read and check.
    for (int i = 0; i < 20; i++) {
      writeCleanFile(legacyDir, keys[i], "val" + i);
      writeCleanFile(compactDir, keys[i], "val" + i);
    }

    DiskLruCache legacy = DiskLruCache.open(legacyDir, APP_VERSION, 1_000_000L);
    DiskLruCache compact = DiskLruCache.open(compactDir, APP_VERSION, 1_000_000L, true);
    try {
      assertThat(compact.size()).isEqualTo(legacy.size());
      assertThat(compact.size()).isEqualTo(entryCount * 100L);

      // Promote oldest 5 entries via get().
      for (int i = 0; i < 5; i++) {
        DiskLruCache.Value legacyVal = legacy.get(keys[i]);
        DiskLruCache.Value compactVal = compact.get(keys[i]);
        assertThat(compactVal).isNotNull();
        assertThat(compactVal.getString()).isEqualTo(legacyVal.getString());
        assertThat(compactVal.getLength()).isEqualTo(legacyVal.getLength());
      }

      // Shrink maxSize so entries 5..5999 (all but the 5 promoted + last 5) get evicted.
      legacy.setMaxSize(1000L);
      compact.setMaxSize(1000L);
      legacy.flush();
      compact.flush();

      assertThat(compact.size()).isEqualTo(legacy.size());
      assertThat(compact.size()).isEqualTo(1000L);

      // Promoted oldest entries must remain; unpromoted entry 5 must be evicted.
      for (int i = 0; i < 5; i++) {
        assertThat(compact.get(keys[i])).isNotNull();
        assertThat(legacy.get(keys[i])).isNotNull();
      }
      assertThat(compact.get(keys[5])).isNull();
      assertThat(legacy.get(keys[5])).isNull();
    } finally {
      legacy.close();
      compact.close();
    }

    assertThat(readJournalLines(compactDir)).isEqualTo(readJournalLines(legacyDir));
  }

  @Test
  public void boundaryAndMixedKeysPreserveCaseAndGlobalLruEvictionOrderAcrossReopen()
      throws Exception {
    String allZeros = repeatChar('0', 64);
    String allFs = repeatChar('f', 64);
    String seq1 = repeatChar('0', 63) + "1";
    String seq2 = repeatChar('0', 63) + "2";
    String upperHex = repeatChar('A', 64);
    String lowerHexOfA = repeatChar('a', 64);
    String shortHex = repeatChar('a', 63);
    String longHex = repeatChar('a', 65);
    String nonHex = "custom_key-1";

    String[] keys =
        new String[] {
          allZeros, allFs, seq1, seq2, upperHex, lowerHexOfA, shortHex, longHex, nonHex
        };

    File legacyDir = tempDir.newFolder("mixed_legacy");
    File compactDir = tempDir.newFolder("mixed_compact");
    DiskLruCache legacy = DiskLruCache.open(legacyDir, APP_VERSION, 100);
    DiskLruCache compact = DiskLruCache.open(compactDir, APP_VERSION, 100, true);
    try {
      for (int i = 0; i < keys.length; i++) {
        String val = "v" + i + "xx";
        writeValue(legacy, keys[i], val);
        writeValue(compact, keys[i], val);
      }

      // Access an alternating mix of hex and non-hex keys to test global LRU order.
      assertThat(compact.get(allZeros).getString()).isEqualTo(legacy.get(allZeros).getString());
      assertThat(compact.get(upperHex).getString()).isEqualTo(legacy.get(upperHex).getString());
      assertThat(compact.get(nonHex).getString()).isEqualTo(legacy.get(nonHex).getString());
      assertThat(compact.get(lowerHexOfA).getString())
          .isEqualTo(legacy.get(lowerHexOfA).getString());
    } finally {
      legacy.close();
      compact.close();
    }

    // Reopen with tight maxSize (16 bytes -> holds only the 4 most recently used 4-byte entries).
    legacy = DiskLruCache.open(legacyDir, APP_VERSION, 16);
    compact = DiskLruCache.open(compactDir, APP_VERSION, 16, true);
    try {
      legacy.flush();
      compact.flush();
      assertThat(compact.size()).isEqualTo(legacy.size());
      for (String key : keys) {
        DiskLruCache.Value legacyVal = legacy.get(key);
        DiskLruCache.Value compactVal = compact.get(key);
        if (legacyVal == null) {
          assertThat(compactVal).isNull();
        } else {
          assertThat(compactVal).isNotNull();
          assertThat(compactVal.getString()).isEqualTo(legacyVal.getString());
        }
      }
    } finally {
      legacy.close();
      compact.close();
    }

    assertThat(readJournalLines(compactDir)).isEqualTo(readJournalLines(legacyDir));
  }

  @Test
  public void randomizedWorkloadDifferentialEquivalenceAgainstLegacy() throws Exception {
    File legacyDir = tempDir.newFolder("fuzz_legacy");
    File compactDir = tempDir.newFolder("fuzz_compact");
    String[] pool = new String[60];
    for (int i = 0; i < 45; i++) {
      pool[i] = sha256Hex("item-" + i);
    }
    for (int i = 45; i < 60; i++) {
      pool[i] = "non_hex_key_" + i;
    }

    Random rng = new Random(20261224L);
    DiskLruCache legacy = DiskLruCache.open(legacyDir, APP_VERSION, 256);
    DiskLruCache compact = DiskLruCache.open(compactDir, APP_VERSION, 256, true);
    try {
      for (int step = 0; step < 1000; step++) {
        String key = pool[rng.nextInt(pool.length)];
        int op = rng.nextInt(10);
        if (op < 4) {
          // Put / update entry, then flush both deterministically so background trimToSize()
          // threads cannot race against subsequent reads/edits in different orders.
          String payload = repeatChar((char) ('a' + (step % 26)), 1 + rng.nextInt(32));
          writeValue(legacy, key, payload);
          writeValue(compact, key, payload);
          drainAndFlush(legacy);
          drainAndFlush(compact);
        } else if (op < 7) {
          // Read entry.
          DiskLruCache.Value lv = legacy.get(key);
          DiskLruCache.Value cv = compact.get(key);
          if (lv == null) {
            assertThat(cv).isNull();
          } else {
            assertThat(cv).isNotNull();
            assertThat(cv.getString()).isEqualTo(lv.getString());
            assertThat(cv.getLength()).isEqualTo(lv.getLength());
            if (rng.nextInt(5) == 0) {
              // Edit via snapshot Value.edit() (checks sequenceNumber parity).
              DiskLruCache.Editor le = lv.edit();
              DiskLruCache.Editor ce = cv.edit();
              assertThat(ce != null).isEqualTo(le != null);
              if (le != null) {
                if (rng.nextBoolean()) {
                  le.set("snap" + step);
                  ce.set("snap" + step);
                  le.commit();
                  ce.commit();
                } else {
                  le.abort();
                  ce.abort();
                }
                drainAndFlush(legacy);
                drainAndFlush(compact);
              }
            }
          }
          drainExecutor(legacy);
          drainExecutor(compact);
        } else if (op < 9) {
          // Remove entry.
          assertThat(compact.remove(key)).isEqualTo(legacy.remove(key));
          drainExecutor(legacy);
          drainExecutor(compact);
        } else {
          // Flush + reopen periodically to test journal replay equivalence.
          drainAndFlush(legacy);
          drainAndFlush(compact);
          assertThat(compact.size()).isEqualTo(legacy.size());
          legacy.close();
          compact.close();
          assertThat(readJournalLines(compactDir)).isEqualTo(readJournalLines(legacyDir));
          legacy = DiskLruCache.open(legacyDir, APP_VERSION, 256);
          compact = DiskLruCache.open(compactDir, APP_VERSION, 256, true);
        }
        assertThat(compact.size()).isEqualTo(legacy.size());
      }
      drainAndFlush(legacy);
      drainAndFlush(compact);
      assertThat(compact.size()).isEqualTo(legacy.size());
    } finally {
      legacy.close();
      compact.close();
    }

    assertThat(readJournalLines(compactDir)).isEqualTo(readJournalLines(legacyDir));
  }

  @Test
  public void compactIndex10000OpIsomorphismAgainstLinkedHashMap() throws Exception {
    CompactHexLruIndex compact = new CompactHexLruIndex();
    LinkedHashMap<String, long[]> reference = new LinkedHashMap<>(0, 0.75f, true);
    String[] keys = new String[200];
    for (int i = 0; i < 160; i++) {
      keys[i] = sha256Hex("iso-" + i);
    }
    for (int i = 160; i < 180; i++) {
      keys[i] = repeatChar('0', 60) + String.format("%04x", i);
    }
    for (int i = 180; i < 200; i++) {
      keys[i] = "NON_HEX_" + i;
    }

    Random rng = new Random(42L);
    for (int step = 0; step < 10000; step++) {
      String key = keys[rng.nextInt(keys.length)];
      int op = rng.nextInt(10);
      if (op < 4) {
        long len = rng.nextInt(50) == 0 ? 0x1_0000_0000L + step : rng.nextInt(100_000);
        long seq = rng.nextInt(50) == 0 ? 0x1_0000_0000L + step : step;
        boolean readable = rng.nextBoolean();
        int slot =
            rng.nextBoolean()
                ? compact.getOrCreate(key)
                : compact.getOrCreateRange("CLEAN " + key + " 1", 6, 6 + key.length());
        compact.setLength(slot, len);
        compact.setSequenceNumber(slot, seq);
        compact.setReadable(slot, readable);

        long[] meta = reference.get(key);
        if (meta == null) {
          meta = new long[3];
          reference.put(key, meta);
        }
        meta[0] = len;
        meta[1] = seq;
        meta[2] = readable ? 1L : 0L;
      } else if (op < 7) {
        int slot = compact.getSlot(key);
        long[] meta = reference.get(key);
        if (meta == null) {
          assertThat(slot).isEqualTo(CompactHexLruIndex.NO_SLOT);
        } else {
          assertThat(slot).isNotEqualTo(CompactHexLruIndex.NO_SLOT);
          assertThat(compact.getKey(slot)).isEqualTo(key);
          assertThat(compact.getLength(slot)).isEqualTo(meta[0]);
          assertThat(compact.getSequenceNumber(slot)).isEqualTo(meta[1]);
          assertThat(compact.isReadable(slot)).isEqualTo(meta[2] == 1L);
        }
      } else if (op < 9) {
        if (rng.nextBoolean()) {
          compact.removeRange("REMOVE " + key, 7, 7 + key.length());
        } else {
          int slot = compact.getSlot(key);
          if (slot != CompactHexLruIndex.NO_SLOT) {
            compact.removeSlot(slot);
          }
        }
        reference.remove(key);
      } else if (!reference.isEmpty()) {
        // Evict LRU head.
        String expectedHead = reference.keySet().iterator().next();
        int actualHeadSlot = compact.headSlot();
        assertThat(compact.getKey(actualHeadSlot)).isEqualTo(expectedHead);
        compact.removeSlot(actualHeadSlot);
        reference.remove(expectedHead);
      }
      assertThat(compact.size()).isEqualTo(reference.size());
    }

    // Verify full LRU iteration order and metadata match LinkedHashMap identically.
    List<String> expectedOrder = new ArrayList<>(reference.keySet());
    List<String> actualOrder = new ArrayList<>(compact.size());
    for (int slot = compact.headSlot();
        slot != CompactHexLruIndex.NO_SLOT;
        slot = compact.nextSlot(slot)) {
      String k = compact.getKey(slot);
      actualOrder.add(k);
      long[] expectedMeta = reference.get(k);
      assertThat(expectedMeta).isNotNull();
      assertThat(compact.getLength(slot)).isEqualTo(expectedMeta[0]);
      assertThat(compact.getSequenceNumber(slot)).isEqualTo(expectedMeta[1]);
      assertThat(compact.isReadable(slot)).isEqualTo(expectedMeta[2] == 1L);
    }
    assertThat(actualOrder).isEqualTo(expectedOrder);
  }

  @Test
  public void closeWithMultipleActiveEditorsAbortsInExactLruOrder() throws Exception {
    File legacyDir = tempDir.newFolder("editors_legacy");
    File compactDir = tempDir.newFolder("editors_compact");
    String k1 = sha256Hex("e1");
    String k2 = sha256Hex("e2");
    String k3 = sha256Hex("e3");

    DiskLruCache legacy = DiskLruCache.open(legacyDir, APP_VERSION, 1024);
    DiskLruCache compact = DiskLruCache.open(compactDir, APP_VERSION, 1024, true);
    try {
      assertThat(legacy.edit(k1)).isNotNull();
      assertThat(compact.edit(k1)).isNotNull();
      assertThat(legacy.edit(k2)).isNotNull();
      assertThat(compact.edit(k2)).isNotNull();
      assertThat(legacy.edit(k3)).isNotNull();
      assertThat(compact.edit(k3)).isNotNull();
      // Concurrent second edit must return null.
      assertThat(legacy.edit(k2)).isNull();
      assertThat(compact.edit(k2)).isNull();
    } finally {
      legacy.close();
      compact.close();
    }

    assertThat(readJournalLines(compactDir)).isEqualTo(readJournalLines(legacyDir));
  }

  @Test
  public void compactIndexChurnEvictionsReusesSlotsAndKeepsCapacityBounded() throws Exception {
    CompactHexLruIndex index = new CompactHexLruIndex();
    int window = 50;
    for (int i = 0; i < 5000; i++) {
      String key = sha256Hex("churn-" + i);
      int slot = index.getOrCreate(key);
      index.setReadable(slot, true);
      index.setLength(slot, 128L);
      if (index.size() > window) {
        index.removeSlot(index.headSlot());
      }
    }

    assertThat(index.size()).isEqualTo(window);
    // Slot array grows with 1.5x steps up to ~81 slots for a 50-entry window and never leaks.
    assertThat(index.slotCapacity()).isLessThan(128);
    // Every key in the final 50-entry window must be found with exact key round-trip.
    for (int i = 4950; i < 5000; i++) {
      String expectedKey = sha256Hex("churn-" + i);
      int slot = index.getSlot(expectedKey);
      assertThat(slot).isNotEqualTo(CompactHexLruIndex.NO_SLOT);
      assertThat(index.getKey(slot)).isEqualTo(expectedKey);
      assertThat(index.getLength(slot)).isEqualTo(128L);
    }
    // Earlier evicted keys must be absent.
    for (int i = 0; i < 100; i++) {
      assertThat(index.getSlot(sha256Hex("churn-" + i))).isEqualTo(CompactHexLruIndex.NO_SLOT);
    }
  }

  @Test
  public void compactIndexLargeLengthsAndSequenceNumbersRoundTripAndDowngrade() throws Exception {
    CompactHexLruIndex index = new CompactHexLruIndex();
    String key = sha256Hex("large-metadata");
    int slot = index.getOrCreate(key);

    long[] testValues =
        new long[] {
          0L, 1L, Integer.MAX_VALUE, 0xFFFFFFFFL, 0x1_0000_0000L, Long.MAX_VALUE, -1L, 42L
        };

    for (long value : testValues) {
      index.setLength(slot, value);
      assertThat(index.getLength(slot)).isEqualTo(value);
      index.setSequenceNumber(slot, value);
      assertThat(index.getSequenceNumber(slot)).isEqualTo(value);
    }

    // Remove and reallocate slot to ensure large metadata entries are cleared cleanly.
    index.setLength(slot, Long.MAX_VALUE);
    index.setSequenceNumber(slot, Long.MAX_VALUE);
    index.removeSlot(slot);

    int reusedSlot = index.getOrCreate(sha256Hex("fresh-key"));
    assertThat(reusedSlot).isEqualTo(slot);
    assertThat(index.getLength(reusedSlot)).isEqualTo(0L);
    assertThat(index.getSequenceNumber(reusedSlot)).isEqualTo(0L);
  }

  private static void drainExecutor(DiskLruCache cache) throws Exception {
    cache.executorService.submit(() -> null).get();
  }

  private static void drainAndFlush(DiskLruCache cache) throws Exception {
    drainExecutor(cache);
    cache.flush();
  }

  private static void writeValue(DiskLruCache cache, String key, String value) throws IOException {
    DiskLruCache.Editor editor = cache.edit(key);
    assertThat(editor).isNotNull();
    editor.set(value);
    editor.commit();
  }

  private static void writeSyntheticJournal(File dir, String[] keys, long length)
      throws IOException {
    File journal = new File(dir, JOURNAL_FILE);
    try (BufferedWriter writer =
        new BufferedWriter(
            new OutputStreamWriter(new FileOutputStream(journal), StandardCharsets.UTF_8))) {
      writer.write(MAGIC + "\n" + VERSION_1 + "\n" + APP_VERSION + "\n1\n\n");
      for (String key : keys) {
        writer.write("CLEAN " + key + " " + length + "\n");
      }
    }
  }

  private static void writeCleanFile(File dir, String key, String content) throws IOException {
    try (OutputStreamWriter writer =
        new OutputStreamWriter(
            new FileOutputStream(new File(dir, key + ".0")), StandardCharsets.UTF_8)) {
      writer.write(content);
    }
  }

  private static List<String> readJournalLines(File dir) throws IOException {
    List<String> lines = new ArrayList<>();
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(
                new FileInputStream(new File(dir, JOURNAL_FILE)), StandardCharsets.UTF_8))) {
      String line;
      while ((line = reader.readLine()) != null) {
        lines.add(line);
      }
    }
    return lines;
  }

  private static String sha256Hex(String input) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    byte[] bytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
    char[] chars = new char[64];
    for (int i = 0; i < bytes.length; i++) {
      int v = bytes[i] & 0xFF;
      chars[i * 2] = HEX_DIGITS.charAt(v >>> 4);
      chars[i * 2 + 1] = HEX_DIGITS.charAt(v & 0x0F);
    }
    return new String(chars);
  }

  private static String repeatChar(char c, int count) {
    char[] chars = new char[count];
    Arrays.fill(chars, c);
    return new String(chars);
  }
}
