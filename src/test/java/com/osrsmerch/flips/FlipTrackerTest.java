package com.osrsmerch.flips;

import com.osrsmerch.engine.GeTax;
import com.osrsmerch.flips.OfferUpdate.State;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Before;
import org.junit.Test;

public class FlipTrackerTest
{
	/** Non-exempt item: 2% tax per unit. */
	private static final int ITEM = 2;
	private static final Instant T0 = Instant.parse("2026-01-01T10:00:00Z");

	private FlipTracker tracker;
	private int clock;

	@Before
	public void setUp()
	{
		tracker = new FlipTracker(ZoneOffset.UTC);
		tracker.load(AccountStore.empty(), T0);
		clock = 0;
	}

	private Instant now()
	{
		return T0.plusSeconds(60L * ++clock);
	}

	private void live(int slot, State state, long price, int total, int filled, long spent)
	{
		tracker.onOffer(new OfferUpdate(slot, ITEM, state, price, total, filled, spent, false), now());
	}

	private void replay(int slot, State state, long price, int total, int filled, long spent)
	{
		tracker.onOffer(new OfferUpdate(slot, ITEM, state, price, total, filled, spent, true), now());
	}

	private AccountStore store()
	{
		return tracker.snapshotForSave();
	}

	private int openUnits()
	{
		return store().getOpenLots().stream().mapToInt(AccountStore.BuyLot::getRemaining).sum();
	}

	private List<Flip> flips()
	{
		return store().getFlips();
	}

	@Test
	public void completedBuyThenSellMakesOneFlip()
	{
		live(0, State.BUYING, 1_000, 100, 0, 0);
		live(0, State.BOUGHT, 1_000, 100, 100, 100_000);
		live(1, State.SELLING, 1_100, 100, 0, 0);
		live(1, State.SOLD, 1_100, 100, 100, 110_000);

		assertEquals(1, flips().size());
		Flip f = flips().get(0);
		assertEquals(100, f.getQuantity());
		assertEquals(100_000, f.getBuyTotal());
		assertEquals(110_000, f.getSellTotal());
		assertEquals(2_200, f.getTax());
		assertEquals(7_800, f.getProfit());
		assertEquals(0, openUnits());
	}

	@Test
	public void partialBuyThenCancelKeepsFilledUnits()
	{
		live(0, State.BUYING, 1_000, 100, 40, 40_000);
		live(0, State.CANCELLED_BUY, 1_000, 100, 40, 40_000);

		assertEquals(40, openUnits());
		assertEquals(1, store().getOpenLots().size());
		assertEquals(40_000, store().getOpenLots().get(0).getCost());
	}

	@Test
	public void loginReplayOfIdenticalOfferMakesNoTrade()
	{
		live(0, State.BUYING, 1_000, 100, 40, 40_000);
		replay(0, State.BUYING, 1_000, 100, 40, 40_000);

		assertEquals(40, openUnits());
		assertEquals(1, store().getOpenLots().size());
	}

	@Test
	public void loginReplayOfUnknownSlotIsBaselineOnly()
	{
		replay(3, State.BUYING, 1_000, 100, 40, 40_000);

		assertEquals(0, openUnits());
		AccountStore.SlotState s = store().getSlots().get(3);
		assertNotNull(s);
		assertEquals(40, s.getFilled());
		assertEquals(40_000, s.getSpent());
	}

	@Test
	public void offlineFillIsCountedOnce()
	{
		live(0, State.BUYING, 1_000, 100, 40, 40_000);
		replay(0, State.BUYING, 1_000, 100, 70, 70_000);
		replay(0, State.BUYING, 1_000, 100, 70, 70_000);

		assertEquals(70, openUnits());
		List<AccountStore.BuyLot> lots = store().getOpenLots();
		assertEquals(2, lots.size());
		assertEquals(30, lots.get(1).getRemaining());
		assertEquals(30_000, lots.get(1).getCost());
	}

	@Test
	public void emptyClearsSlotWithoutTrade()
	{
		live(0, State.BUYING, 1_000, 100, 40, 40_000);
		live(0, State.EMPTY, 0, 0, 0, 0);

		assertNull(store().getSlots().get(0));
		assertEquals(40, openUnits());
		assertTrue(flips().isEmpty());
	}

	@Test
	public void differentLiveOfferInStoredSlotTradesFullFilled()
	{
		live(0, State.BUYING, 1_000, 100, 40, 40_000);
		live(0, State.BUYING, 900, 50, 5, 4_500);

		assertEquals(45, openUnits());
		List<AccountStore.BuyLot> lots = store().getOpenLots();
		assertEquals(2, lots.size());
		assertEquals(5, lots.get(1).getRemaining());
		assertEquals(4_500, lots.get(1).getCost());
	}

	@Test
	public void sellsConsumeLotsOldestFirst()
	{
		live(0, State.BOUGHT, 1_000, 50, 50, 50_000);
		live(1, State.BOUGHT, 1_050, 50, 50, 52_500);
		live(2, State.SOLD, 1_100, 60, 60, 66_000);

		assertEquals(2, flips().size());
		Flip a = flips().get(0);
		assertEquals(50, a.getQuantity());
		assertEquals(50_000, a.getBuyTotal());
		assertEquals(55_000, a.getSellTotal());
		Flip b = flips().get(1);
		assertEquals(10, b.getQuantity());
		assertEquals(10_500, b.getBuyTotal());
		assertEquals(11_000, b.getSellTotal());

		assertEquals(1, store().getOpenLots().size());
		AccountStore.BuyLot left = store().getOpenLots().get(0);
		assertEquals(40, left.getRemaining());
		assertEquals(42_000, left.getCost());
	}

	@Test
	public void sellWithoutOpenLotMakesNoFlip()
	{
		live(0, State.SOLD, 1_100, 10, 10, 11_000);

		assertTrue(flips().isEmpty());
		assertEquals(0, openUnits());
	}

	@Test
	public void tradeTotalIsSpentDeltaNotUnitPrice()
	{
		live(0, State.BUYING, 1_000, 100, 40, 40_000);
		live(0, State.BUYING, 1_000, 100, 70, 70_500);

		List<AccountStore.BuyLot> lots = store().getOpenLots();
		assertEquals(30, lots.get(1).getRemaining());
		assertEquals(30_500, lots.get(1).getCost());
	}

	@Test
	public void buyCostSplitsExactlyOverSells()
	{
		live(0, State.BOUGHT, 334, 3, 3, 1_000);
		live(1, State.SOLD, 400, 1, 1, 400);
		live(2, State.SOLD, 400, 2, 2, 800);

		assertEquals(2, flips().size());
		assertEquals(333, flips().get(0).getBuyTotal());
		assertEquals(667, flips().get(1).getBuyTotal());
		assertEquals(1_000, flips().stream().mapToLong(Flip::getBuyTotal).sum());
		assertEquals(0, openUnits());

		long tax = flips().stream().mapToLong(Flip::getTax).sum();
		assertEquals(3 * GeTax.tax(ITEM, 400), tax);
		assertEquals(1_200 - tax - 1_000, flips().stream().mapToLong(Flip::getProfit).sum());
	}

	@Test
	public void sellTotalSplitsExactlyOverLots()
	{
		live(0, State.BOUGHT, 100, 1, 1, 100);
		live(1, State.BOUGHT, 100, 2, 2, 200);
		live(2, State.SOLD, 333, 3, 3, 1_000);

		assertEquals(2, flips().size());
		assertEquals(333, flips().get(0).getSellTotal());
		assertEquals(667, flips().get(1).getSellTotal());
		assertEquals(1_000, flips().stream().mapToLong(Flip::getSellTotal).sum());
	}

	// ---- part 2: buy-limit windows and profit summary (T036, fails until T038) ----

	private void liveAt(Instant at, int slot, State state, long price, int total, int filled, long spent)
	{
		tracker.onOffer(new OfferUpdate(slot, ITEM, state, price, total, filled, spent, false), at);
	}

	private FlipTracker.View viewAt(Instant at)
	{
		tracker.tick(at);
		return tracker.view();
	}

	@Test
	public void buyOpensWindowWithBoughtUnits()
	{
		liveAt(T0, 0, State.BOUGHT, 1_000, 300, 300, 300_000);

		FlipTracker.View v = viewAt(T0.plusSeconds(1));
		assertEquals(Integer.valueOf(300), v.getBoughtInWindow().get(ITEM));
		assertEquals(1, v.getWindows().size());
		assertEquals(ITEM, v.getWindows().get(0).getItemId());
		assertEquals(300, v.getWindows().get(0).getBought());
	}

	@Test
	public void windowResetsFourHoursAfterFirstBuy()
	{
		liveAt(T0, 0, State.BOUGHT, 1_000, 300, 300, 300_000);

		Instant now = T0.plus(Duration.ofHours(3).plusMinutes(10));
		FlipTracker.View v = viewAt(now);
		FlipTracker.ActiveWindow w = v.getWindows().get(0);
		assertEquals(T0.plus(Duration.ofHours(4)), w.getResetsAt());
		assertEquals(Duration.ofMinutes(50), Duration.between(now, w.getResetsAt()));
	}

	@Test
	public void windowIsGoneAtStartPlusFourHoursAndNewBuyStartsNewWindow()
	{
		liveAt(T0, 0, State.BOUGHT, 1_000, 300, 300, 300_000);

		Instant end = T0.plus(Duration.ofHours(4));
		FlipTracker.View expired = viewAt(end);
		assertTrue(expired.getWindows().isEmpty());
		assertFalse(expired.getBoughtInWindow().containsKey(ITEM));

		liveAt(end, 1, State.BOUGHT, 1_000, 50, 50, 50_000);
		FlipTracker.View v = viewAt(end.plusSeconds(1));
		assertEquals(Integer.valueOf(50), v.getBoughtInWindow().get(ITEM));
		assertEquals(end.plus(Duration.ofHours(4)), v.getWindows().get(0).getResetsAt());
	}

	@Test
	public void partialBuyThenCancelAddsOnlyFilledUnitsToWindow()
	{
		liveAt(T0, 0, State.BUYING, 1_000, 100, 40, 40_000);
		liveAt(T0.plusSeconds(60), 0, State.CANCELLED_BUY, 1_000, 100, 40, 40_000);

		FlipTracker.View v = viewAt(T0.plusSeconds(120));
		assertEquals(Integer.valueOf(40), v.getBoughtInWindow().get(ITEM));
	}

	@Test
	public void restoredStoreKeepsWindowBoughtAndStart()
	{
		liveAt(T0, 0, State.BOUGHT, 1_000, 300, 300, 300_000);
		AccountStore saved = tracker.snapshotForSave();

		FlipTracker restored = new FlipTracker(ZoneOffset.UTC);
		Instant relogin = T0.plus(Duration.ofHours(1));
		restored.load(saved, relogin);
		restored.tick(relogin);

		FlipTracker.View v = restored.view();
		assertEquals(Integer.valueOf(300), v.getBoughtInWindow().get(ITEM));
		assertEquals(T0.plus(Duration.ofHours(4)), v.getWindows().get(0).getResetsAt());
		assertEquals(T0, restored.snapshotForSave().getLimitWindows().get(0).getStart());
	}

	private static Flip flipSoldAt(String sellTime, long profit)
	{
		Instant sold = Instant.parse(sellTime);
		return new Flip(ITEM, 1, 1_000, 1_000 + profit, 0, profit, sold.minusSeconds(600), sold);
	}

	private FlipTracker summaryTracker(Instant sessionStart)
	{
		AccountStore store = AccountStore.empty();
		// Zone is UTC+2, so local midnight on 2026-01-02 is 2026-01-01T22:00Z.
		store.getFlips().add(flipSoldAt("2026-01-01T20:00:00Z", 100)); // before local midnight
		store.getFlips().add(flipSoldAt("2026-01-01T23:00:00Z", 200)); // after local midnight
		store.getFlips().add(flipSoldAt("2026-01-02T09:00:00Z", 400));
		FlipTracker t = new FlipTracker(ZoneOffset.ofHours(2));
		t.load(store, sessionStart);
		return t;
	}

	@Test
	public void profitSummaryGroupsBySessionTodayAndAllTime()
	{
		Instant now = Instant.parse("2026-01-02T10:00:00Z");
		FlipTracker t = summaryTracker(Instant.parse("2026-01-02T08:00:00Z"));
		t.tick(now);

		FlipTracker.ProfitSummary s = t.view().getSummary();
		assertEquals(400, s.getSession());
		assertEquals(600, s.getToday());
		assertEquals(700, s.getAllTime());
	}

	@Test
	public void relogDropsEarlierFlipsFromSessionButNotTodayOrAllTime()
	{
		Instant now = Instant.parse("2026-01-02T10:00:00Z");
		FlipTracker t = summaryTracker(Instant.parse("2026-01-02T08:00:00Z"));
		t.startSession(Instant.parse("2026-01-02T09:30:00Z"));
		t.tick(now);

		FlipTracker.ProfitSummary s = t.view().getSummary();
		assertEquals(0, s.getSession());
		assertEquals(600, s.getToday());
		assertEquals(700, s.getAllTime());
	}

	@Test
	public void manualCapitalSetterPersistsInSnapshotAndReportsChange()
	{
		assertNull(tracker.getManualCapital());
		assertTrue(tracker.setManualCapital(5_000_000L));
		assertFalse(tracker.setManualCapital(5_000_000L));
		assertEquals(Long.valueOf(5_000_000L), store().getManualCapital());
		assertTrue(tracker.setManualCapital(null));
		assertNull(store().getManualCapital());
	}

	@Test
	public void toggleFavouriteKeepsOrderAndUniquenessAndPublishes()
	{
		tracker.toggleFavourite(30);
		tracker.toggleFavourite(10);
		tracker.toggleFavourite(20);
		assertEquals(java.util.Arrays.asList(30, 10, 20), tracker.view().getFavourites());
		tracker.toggleFavourite(10);
		assertEquals(java.util.Arrays.asList(30, 20), tracker.view().getFavourites());
		tracker.toggleFavourite(10);
		assertEquals(java.util.Arrays.asList(30, 20, 10), store().getFavourites());
	}

	@Test
	public void unfavouritingRemovesThreshold()
	{
		tracker.toggleFavourite(10);
		assertTrue(tracker.setThreshold(10, 500L));
		assertEquals(Long.valueOf(500L), tracker.view().getThresholds().get(10));
		tracker.toggleFavourite(10);
		assertTrue(tracker.view().getThresholds().isEmpty());
		assertTrue(store().getThresholds().isEmpty());
	}

	@Test
	public void thresholdRequiresFavouriteAndPositiveGp()
	{
		assertFalse(tracker.setThreshold(10, 500L));
		tracker.toggleFavourite(10);
		assertFalse(tracker.setThreshold(10, 0L));
		assertFalse(tracker.setThreshold(10, -5L));
		assertTrue(tracker.view().getThresholds().isEmpty());
		assertTrue(tracker.setThreshold(10, 500L));
		assertFalse(tracker.setThreshold(10, 500L));
		assertTrue(tracker.setThreshold(10, 600L));
		assertEquals(Long.valueOf(600L), tracker.view().getThresholds().get(10));
	}

	@Test
	public void nullClearsThreshold()
	{
		tracker.toggleFavourite(10);
		tracker.setThreshold(10, 500L);
		assertTrue(tracker.setThreshold(10, null));
		assertFalse(tracker.setThreshold(10, null));
		assertTrue(tracker.view().getThresholds().isEmpty());
		assertEquals(java.util.Collections.singletonList(10), tracker.view().getFavourites());
	}

	@Test
	public void favouritesAndThresholdsSurviveSnapshotAndLoad()
	{
		tracker.toggleFavourite(10);
		tracker.toggleFavourite(20);
		tracker.setThreshold(20, 700L);
		FlipTracker restored = new FlipTracker(ZoneOffset.UTC);
		restored.load(tracker.snapshotForSave(), T0);
		assertEquals(java.util.Arrays.asList(10, 20), restored.view().getFavourites());
		assertEquals(Long.valueOf(700L), restored.view().getThresholds().get(20));
	}
}
