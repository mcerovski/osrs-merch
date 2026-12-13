package com.osrsmerch.flips;

import com.google.gson.Gson;
import com.osrsmerch.flips.AccountStore.BuyLot;
import com.osrsmerch.flips.AccountStore.LimitWindow;
import com.osrsmerch.flips.AccountStore.SlotState;
import com.osrsmerch.flips.OfferUpdate.Side;
import com.osrsmerch.flips.OfferUpdate.State;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FlipStoreTest
{
	private static final Instant NOW = Instant.parse("2026-01-01T10:00:00Z");
	private static final long HASH = 123456789L;

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private File baseDir;
	private FlipStore store;

	@Before
	public void setUp()
	{
		baseDir = new File(tmp.getRoot(), "osrs-merch");
		store = new FlipStore(new Gson(), baseDir);
	}

	private File accountDir(long hash)
	{
		return new File(baseDir, Long.toString(hash));
	}

	private File accountFile(long hash)
	{
		return new File(accountDir(hash), "account.json");
	}

	private File corruptFile(long hash)
	{
		return new File(accountDir(hash), "account.json.corrupt-" + NOW.getEpochSecond());
	}

	private void write(long hash, String json) throws IOException
	{
		accountDir(hash).mkdirs();
		Files.write(accountFile(hash).toPath(), json.getBytes(StandardCharsets.UTF_8));
	}

	private static AccountStore full()
	{
		AccountStore s = AccountStore.empty();
		s.setManualCapital(10_000_000L);
		s.getSlots().set(0, new SlotState(2, Side.BUY, State.BUYING, 210, 10000, 4000, 840000));
		s.getSlots().set(5, new SlotState(13190, Side.SELL, State.SELLING, 5000, 3, 1, 4900));
		s.getOpenLots().add(new BuyLot(2, 4000, 840000, NOW.minusSeconds(100)));
		s.getFlips().add(new Flip(2, 100, 100000, 110000, 2200, 7800, NOW.minusSeconds(5000), NOW.minusSeconds(1000)));
		s.getLimitWindows().add(new LimitWindow(2, NOW.minusSeconds(60), 4000));
		s.getFavourites().addAll(Arrays.asList(2, 13190));
		s.getThresholds().put(13190, 5000L);
		return s;
	}

	@Test
	public void roundTripsEveryField()
	{
		AccountStore original = full();
		store.save(HASH, original, NOW);
		assertEquals(original, store.load(HASH, NOW));
	}

	@Test
	public void timesAreEpochSecondsInJson() throws IOException
	{
		store.save(HASH, full(), NOW);
		String json = new String(Files.readAllBytes(accountFile(HASH).toPath()), StandardCharsets.UTF_8);
		assertTrue(json, json.contains("\"time\":" + NOW.minusSeconds(100).getEpochSecond()));
		assertTrue(json, json.contains("\"sellTime\":" + NOW.minusSeconds(1000).getEpochSecond()));
	}

	@Test
	public void missingFileGivesEmpty()
	{
		assertEquals(AccountStore.empty(), store.load(HASH, NOW));
	}

	@Test
	public void twoHashesAreIsolated()
	{
		AccountStore a = full();
		AccountStore b = AccountStore.empty();
		b.setManualCapital(5L);
		store.save(1L, a, NOW);
		store.save(2L, b, NOW);
		assertEquals(a, store.load(1L, NOW));
		assertEquals(b, store.load(2L, NOW));
		assertTrue(accountFile(1L).exists());
		assertTrue(accountFile(2L).exists());
	}

	@Test
	public void corruptFileIsRenamedAndEmptyReturned() throws IOException
	{
		write(HASH, "{ not json");
		assertEquals(AccountStore.empty(), store.load(HASH, NOW));
		assertFalse(accountFile(HASH).exists());
		assertTrue(corruptFile(HASH).exists());
	}

	@Test
	public void emptyFileIsTreatedAsCorrupt() throws IOException
	{
		write(HASH, "");
		assertEquals(AccountStore.empty(), store.load(HASH, NOW));
		assertTrue(corruptFile(HASH).exists());
	}

	@Test
	public void unknownHigherVersionIsTreatedAsCorrupt() throws IOException
	{
		write(HASH, "{\"schemaVersion\":2,\"manualCapital\":99}");
		AccountStore loaded = store.load(HASH, NOW);
		assertNull(loaded.getManualCapital());
		assertFalse(accountFile(HASH).exists());
		assertTrue(corruptFile(HASH).exists());
	}

	@Test
	public void unknownHashNeverTouchesDisk()
	{
		store.save(-1L, full(), NOW);
		assertEquals(AccountStore.empty(), store.load(-1L, NOW));
		assertFalse(baseDir.exists());
	}

	@Test
	public void expiredLimitWindowsPrunedOnLoad() throws IOException
	{
		write(HASH, "{\"schemaVersion\":1,\"limitWindows\":["
			+ "{\"itemId\":1,\"start\":" + NOW.minusSeconds(4 * 3600).getEpochSecond() + ",\"bought\":5},"
			+ "{\"itemId\":2,\"start\":" + NOW.minusSeconds(4 * 3600 - 1).getEpochSecond() + ",\"bought\":6}]}");
		AccountStore loaded = store.load(HASH, NOW);
		assertEquals(1, loaded.getLimitWindows().size());
		assertEquals(2, loaded.getLimitWindows().get(0).getItemId());
	}

	@Test
	public void expiredLimitWindowsPrunedOnSaveWithoutMutatingCaller()
	{
		AccountStore s = AccountStore.empty();
		s.getLimitWindows().add(new LimitWindow(1, NOW.minusSeconds(4 * 3600), 5));
		s.getLimitWindows().add(new LimitWindow(2, NOW.minusSeconds(10), 6));
		store.save(HASH, s, NOW);
		assertEquals(2, s.getLimitWindows().size());
		AccountStore loaded = store.load(HASH, NOW);
		assertEquals(Collections.singletonList(new LimitWindow(2, NOW.minusSeconds(10), 6)), loaded.getLimitWindows());
	}

	@Test
	public void noTmpFileLeftBehindAndOverwriteWorks()
	{
		store.save(HASH, full(), NOW);
		AccountStore second = AccountStore.empty();
		second.setManualCapital(1L);
		store.save(HASH, second, NOW);
		assertFalse(new File(accountDir(HASH), "account.json.tmp").exists());
		assertEquals(second, store.load(HASH, NOW));
	}
}
