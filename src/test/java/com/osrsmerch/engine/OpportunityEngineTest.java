package com.osrsmerch.engine;

import com.osrsmerch.Fixtures;
import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.PricePoint;
import com.osrsmerch.data.model.VolumeWindow;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class OpportunityEngineTest
{
	private static final long NOW_SEC = 1_700_000_000L;
	private static final Instant NOW = Instant.ofEpochSecond(NOW_SEC);
	private static final long HOUR_BASE = NOW_SEC / 3600 * 3600 - 3600;
	private static final int ID = 2;
	private static final double EPS = 1e-9;

	// ---- helpers -------------------------------------------------------------------------

	private static OpportunityEngine engine()
	{
		return new OpportunityEngine(new Random(42));
	}

	private static RankingSettings.RankingSettingsBuilder settings()
	{
		return RankingSettings.builder()
			.capital(100_000_000L)
			.capitalSource(RankingSettings.CapitalSource.MANUAL)
			.freeSlots(8)
			.fillShare(0.10);
	}

	private static List<HourlyVolumes> hours(int id, long[] highVols, long[] lowVols, double avgHigh, double avgLow)
	{
		List<HourlyVolumes> list = new ArrayList<>();
		for (int i = 0; i < 4; i++)
		{
			list.add(new HourlyVolumes(HOUR_BASE - 3600L * i,
				Map.of(id, new VolumeWindow(avgHigh, highVols[i], avgLow, lowVols[i]))));
		}
		return list;
	}

	private static long[] vols(long each)
	{
		return new long[] {each, each, each, each};
	}

	private static MarketSnapshot snapshot(ItemMeta meta, PricePoint price, List<HourlyVolumes> hrs,
		boolean fromCache, boolean offline)
	{
		Map<Integer, ItemMeta> items = new HashMap<>();
		Map<Integer, PricePoint> latest = new HashMap<>();
		if (meta != null)
		{
			items.put(meta.getId(), meta);
		}
		if (price != null)
		{
			latest.put(ID, price);
		}
		return MarketSnapshot.of(items, latest, hrs, NOW, null, fromCache, offline);
	}

	private static ItemMeta meta(Integer limit)
	{
		return new ItemMeta(ID, "Test item", limit, false);
	}

	private static PricePoint price(long high, long low, long ageSeconds)
	{
		return new PricePoint(high, NOW_SEC - ageSeconds, low, NOW_SEC - ageSeconds);
	}

	/** high 1,000,000 / low 950,000, 4 x 5000 volume both sides, avg spread equal to current spread. */
	private static MarketSnapshot base(long ageSeconds, boolean fromCache, boolean offline)
	{
		return snapshot(meta(null), price(1_000_000, 950_000, ageSeconds),
			hours(ID, vols(5000), vols(5000), 1_000_000, 950_000), fromCache, offline);
	}

	private static List<Opportunity> rank(MarketSnapshot s, RankingSettings rs)
	{
		return engine().rank(s, rs, Map.of(), NOW);
	}

	private static Opportunity single(MarketSnapshot s, RankingSettings rs)
	{
		List<Opportunity> r = rank(s, rs);
		assertEquals(1, r.size());
		return r.get(0);
	}

	// ---- formulas ------------------------------------------------------------------------

	@Test
	public void computesTaxProfitRoiAndPrices()
	{
		Opportunity o = single(base(0, false, false), settings().build());
		assertEquals(950_000, o.getBuyAt());
		assertEquals(1_000_000, o.getSellAt());
		assertEquals(20_000, o.getTax());
		assertEquals(30_000, o.getProfitPerUnit());
		assertEquals(30_000.0 / 950_000.0, o.getRoi(), EPS);
		assertEquals(0.0316, o.getRoi(), 0.0001);
	}

	@Test
	public void volume4hIsMinOfSummedSides()
	{
		MarketSnapshot s = snapshot(meta(null), price(1_000_000, 950_000, 0),
			hours(ID, new long[] {100, 200, 300, 400}, vols(1000), 1_000_000, 950_000), false, false);
		assertEquals(1000, single(s, settings().minVolume4h(0).build()).getVolume4h());

		MarketSnapshot t = snapshot(meta(null), price(1_000_000, 950_000, 0),
			hours(ID, vols(1000), new long[] {10, 20, 30, 40}, 1_000_000, 950_000), false, false);
		assertEquals(100, single(t, settings().minVolume4h(0).build()).getVolume4h());
	}

	@Test
	public void expectedFillIsFlooredVolumeTimesFillShare()
	{
		Opportunity o = single(base(0, false, false), settings().fillShare(0.1234).build());
		assertEquals(20_000, o.getVolume4h());
		assertEquals(2468, o.getExpectedFill());
	}

	@Test
	public void potentialProfitAndScore()
	{
		Opportunity o = single(base(900, false, false), settings().build());
		assertEquals(o.getRecommendedQty() * o.getProfitPerUnit(), o.getPotentialProfit());
		assertEquals(o.getPotentialProfit() * o.getConfidence(), o.getScore(), 1e-6);
	}

	// ---- sizing (table-driven) -----------------------------------------------------------

	private static final class SizingCase
	{
		final String name;
		final Integer buyLimit;
		final int bought;
		final long capital;
		final int freeSlots;
		final long low;
		final long[] highVols;
		final long[] lowVols;
		final double fillShare;
		/** 0 means the item must be excluded. */
		final long expectedQty;

		SizingCase(String name, Integer buyLimit, int bought, long capital, int freeSlots, long low,
			long[] highVols, long[] lowVols, double fillShare, long expectedQty)
		{
			this.name = name;
			this.buyLimit = buyLimit;
			this.bought = bought;
			this.capital = capital;
			this.freeSlots = freeSlots;
			this.low = low;
			this.highVols = highVols;
			this.lowVols = lowVols;
			this.fillShare = fillShare;
			this.expectedQty = expectedQty;
		}
	}

	private static SizingCase sc(String name, Integer limit, int bought, long capital, int slots, long low,
		long[] hv, long[] lv, double fill, long expected)
	{
		return new SizingCase(name, limit, bought, capital, slots, low, hv, lv, fill, expected);
	}

	@Test
	public void recommendedQtyTable()
	{
		// low 1000, high 1100 (tax 22, profit 78); volumes 4 x 1000 per side unless stated -> volume4h 4000
		long[] v = vols(1000);
		SizingCase[] table = {
			sc("buy limit binds", 100, 0, 8_000_000, 8, 1000, v, v, 0.5, 100),
			sc("capital per slot binds", 5000, 0, 400_000, 8, 1000, v, v, 0.5, 50),
			sc("fill share binds", 5000, 0, 8_000_000, 8, 1000, v, v, 0.1, 400),
			sc("capital per slot uses integer division", 5000, 0, 805_999, 8, 1000, v, v, 0.5, 100),
			sc("capital per slot floors qty", 5000, 0, 8_000_000, 8, 1999, v, v, 0.5, 500),
			sc("fill floors fractional expected fill", 5000, 0, 8_000_000, 8, 1000, v, v, 0.1234, 493),
			sc("tie limit and capital", 100, 0, 800_000, 8, 1000, v, v, 0.5, 100),
			sc("tie capital and fill", 5000, 0, 3_200_000, 8, 1000, v, v, 0.1, 400),
			sc("tie limit and fill", 400, 0, 8_000_000, 8, 1000, v, v, 0.1, 400),
			sc("tie all three", 400, 0, 3_200_000, 8, 1000, v, v, 0.1, 400),
			sc("single slot gets all capital", 5000, 0, 300_000, 1, 1000, v, v, 0.5, 300),
			sc("null limit limited by capital", null, 0, 400_000, 8, 1000, v, v, 0.5, 50),
			sc("null limit limited by fill", null, 0, 8_000_000, 8, 1000, v, v, 0.1, 400),
			sc("null limit tie capital and fill", null, 0, 3_200_000, 8, 1000, v, v, 0.1, 400),
			sc("bought 300 of 500 leaves 200", 500, 300, 8_000_000, 8, 1000, v, v, 0.5, 200),
			sc("remaining limit 200 loses to capital 50", 500, 300, 400_000, 8, 1000, v, v, 0.5, 50),
			sc("bought equals limit excluded", 500, 500, 8_000_000, 8, 1000, v, v, 0.5, 0),
			sc("bought above limit excluded", 500, 700, 8_000_000, 8, 1000, v, v, 0.5, 0),
			sc("null limit ignores bought", null, 700, 400_000, 8, 1000, v, v, 0.5, 50),
			sc("thin sell side limits volume", 5000, 0, 8_000_000, 8, 1000, v, vols(100), 0.5, 200),
			sc("thin buy side limits volume", 5000, 0, 8_000_000, 8, 1000, vols(100), v, 0.5, 200),
			sc("capital below one unit excluded", 5000, 0, 7_999, 8, 1000, v, v, 0.5, 0),
			sc("zero capital excluded", 5000, 0, 0, 8, 1000, v, v, 0.5, 0),
			sc("zero buy-side volume excluded", 5000, 0, 8_000_000, 8, 1000, vols(0), v, 0.5, 0),
			sc("zero sell-side volume excluded", 5000, 0, 8_000_000, 8, 1000, v, vols(0), 0.5, 0),
			sc("fill rounds down to zero excluded", 5000, 0, 8_000_000, 8, 1000, vols(1), vols(1), 0.1, 0),
		};

		for (SizingCase c : table)
		{
			MarketSnapshot s = snapshot(meta(c.buyLimit), price(c.low + 100, c.low, 0),
				hours(ID, c.highVols, c.lowVols, c.low + 100, c.low), false, false);
			RankingSettings rs = settings().capital(c.capital).freeSlots(c.freeSlots)
				.fillShare(c.fillShare).minVolume4h(0).build();
			List<Opportunity> r = engine().rank(s, rs, Map.of(ID, c.bought), NOW);

			if (c.expectedQty == 0)
			{
				assertTrue(c.name + ": should be excluded", r.isEmpty());
				continue;
			}
			assertEquals(c.name + ": result count", 1, r.size());
			assertEquals(c.name, c.expectedQty, r.get(0).getRecommendedQty());
			if (c.buyLimit != null)
			{
				assertEquals(c.name + ": remainingLimit", Long.valueOf(c.buyLimit - c.bought),
					r.get(0).getRemainingLimit());
			}
			else
			{
				assertNull(c.name + ": remainingLimit null", r.get(0).getRemainingLimit());
			}
		}
	}

	@Test
	public void boughtInWindowReducesRemainingLimit()
	{
		MarketSnapshot s = snapshot(meta(500), price(1_100, 1_000, 0),
			hours(ID, vols(1000), vols(1000), 1_100, 1_000), false, false);
		RankingSettings rs = settings().capital(8_000_000).fillShare(1.0).build();
		Opportunity o = engine().rank(s, rs, Map.of(ID, 300), NOW).get(0);
		assertEquals(Long.valueOf(200), o.getRemainingLimit());
		assertTrue(o.getRecommendedQty() <= 200);
	}

	// ---- exclusions ----------------------------------------------------------------------

	@Test
	public void excludesItemWithoutMeta()
	{
		MarketSnapshot s = snapshot(null, null, hours(ID, vols(5000), vols(5000), 1, 1), false, false);
		assertTrue(rank(s, settings().build()).isEmpty());
	}

	@Test
	public void excludesNullHighOrLow()
	{
		List<HourlyVolumes> h = hours(ID, vols(5000), vols(5000), 1_000_000, 950_000);
		PricePoint noHigh = new PricePoint(null, null, 950_000L, NOW_SEC);
		PricePoint noLow = new PricePoint(1_000_000L, NOW_SEC, null, null);
		assertTrue(rank(snapshot(meta(null), noHigh, h, false, false), settings().build()).isEmpty());
		assertTrue(rank(snapshot(meta(null), noLow, h, false, false), settings().build()).isEmpty());
	}

	@Test
	public void excludesNonPositiveProfit()
	{
		List<HourlyVolumes> h = hours(ID, vols(5000), vols(5000), 1_000_000, 980_000);
		// high 1,000,000 / low 980,000: tax 20,000 -> profit 0
		assertTrue(rank(snapshot(meta(null), price(1_000_000, 980_000, 0), h, false, false),
			settings().build()).isEmpty());
		// negative
		assertTrue(rank(snapshot(meta(null), price(1_000_000, 990_000, 0), h, false, false),
			settings().build()).isEmpty());
	}

	@Test
	public void excludesStaleLiveItemButKeepsAtExactLimit()
	{
		RankingSettings rs = settings().maxStaleness(Duration.ofMinutes(30)).build();
		assertTrue(rank(base(1801, false, false), rs).isEmpty());
		assertEquals(1, rank(base(1800, false, false), rs).size());
	}

	@Test
	public void excludesWhenEitherSideVolumeIsZero()
	{
		RankingSettings rs = settings().minVolume4h(0).build();
		MarketSnapshot noHigh = snapshot(meta(null), price(1_000_000, 950_000, 0),
			hours(ID, vols(0), vols(5000), 1_000_000, 950_000), false, false);
		MarketSnapshot noLow = snapshot(meta(null), price(1_000_000, 950_000, 0),
			hours(ID, vols(5000), vols(0), 1_000_000, 950_000), false, false);
		assertTrue(rank(noHigh, rs).isEmpty());
		assertTrue(rank(noLow, rs).isEmpty());
	}

	@Test
	public void excludesWhenQtyIsZero()
	{
		RankingSettings rs = settings().capital(1).build();
		assertTrue(rank(base(0, false, false), rs).isEmpty());
	}

	// ---- offline -------------------------------------------------------------------------

	@Test
	public void offlineKeepsOldItemFlaggedStaleWithHalfAgeFactor()
	{
		RankingSettings rs = settings().maxStaleness(Duration.ofMinutes(30)).build();
		Opportunity o = single(base(7200, false, true), rs);
		assertTrue(o.isStale());
		assertEquals(7200, o.getAgeSeconds());
		assertEquals(0.5, o.getConfidence(), EPS);
	}

	@Test
	public void fromCacheKeepsOldItemFlaggedStaleWithHalfAgeFactor()
	{
		RankingSettings rs = settings().maxStaleness(Duration.ofMinutes(30)).build();
		Opportunity o = single(base(7200, true, false), rs);
		assertTrue(o.isStale());
		assertEquals(0.5, o.getConfidence(), EPS);
	}

	@Test
	public void offlineFreshItemIsStillStale()
	{
		Opportunity o = single(base(0, false, true), settings().build());
		assertTrue(o.isStale());
		assertEquals(1.0, o.getConfidence(), EPS);
	}

	// ---- age -----------------------------------------------------------------------------

	@Test
	public void ageUsesOlderOfHighAndLowTime()
	{
		PricePoint p = new PricePoint(1_000_000L, NOW_SEC - 60, 950_000L, NOW_SEC - 600);
		MarketSnapshot s = snapshot(meta(null), p, hours(ID, vols(5000), vols(5000), 1_000_000, 950_000),
			false, false);
		assertEquals(600, single(s, settings().build()).getAgeSeconds());
	}

	@Test
	public void futureTimestampsGiveAgeZero()
	{
		PricePoint p = new PricePoint(1_000_000L, NOW_SEC + 500, 950_000L, NOW_SEC + 900);
		MarketSnapshot s = snapshot(meta(null), p, hours(ID, vols(5000), vols(5000), 1_000_000, 950_000),
			false, false);
		Opportunity o = single(s, settings().build());
		assertEquals(0, o.getAgeSeconds());
		assertFalse(o.isStale());
		assertEquals(1.0, o.getConfidence(), EPS);
	}

	@Test
	public void staleWhenAgeExceedsWarnAge()
	{
		RankingSettings rs = settings().warnAge(Duration.ofMinutes(10)).build();
		assertFalse(single(base(600, false, false), rs).isStale());
		assertTrue(single(base(601, false, false), rs).isStale());
	}

	@Test
	public void staleUsesEffectiveWarnAgeClampedToMaxStaleness()
	{
		RankingSettings rs = settings().warnAge(Duration.ofMinutes(60))
			.maxStaleness(Duration.ofMinutes(5)).build();
		assertFalse(single(base(300, false, false), rs).isStale());
	}

	// ---- confidence (research R5) --------------------------------------------------------

	@Test
	public void ageFactorIsLinearFromOneToHalf()
	{
		RankingSettings rs = settings().maxStaleness(Duration.ofMinutes(30)).build();
		assertEquals(1.0, single(base(0, false, false), rs).getConfidence(), EPS);
		assertEquals(0.75, single(base(900, false, false), rs).getConfidence(), EPS);
		assertEquals(0.5, single(base(1800, false, false), rs).getConfidence(), EPS);
	}

	private static double confidenceForAvgSpread(double avgHigh, double avgLow)
	{
		// current spread is 50,000
		MarketSnapshot s = snapshot(meta(null), price(1_000_000, 950_000, 0),
			hours(ID, vols(5000), vols(5000), avgHigh, avgLow), false, false);
		return single(s, settings().build()).getConfidence();
	}

	@Test
	public void spreadFactorFollowsRatioToAverageSpread()
	{
		assertEquals("spread equal to average", 1.0, confidenceForAvgSpread(1_000_000, 950_000), EPS);
		assertEquals("spread 2x average", 1.0, confidenceForAvgSpread(1_000_000, 975_000), EPS);
		assertEquals("spread below average", 1.0, confidenceForAvgSpread(1_050_000, 950_000), EPS);
		assertEquals("spread 4x average", 0.5, confidenceForAvgSpread(1_000_000, 987_500), EPS);
		assertEquals("spread 8x average", 0.25, confidenceForAvgSpread(1_000_000, 993_750), EPS);
	}

	@Test
	public void spreadFactorIsOneWhenAverageSpreadNotPositive()
	{
		assertEquals(1.0, confidenceForAvgSpread(950_000, 950_000), EPS);
		assertEquals(1.0, confidenceForAvgSpread(940_000, 950_000), EPS);
	}

	@Test
	public void confidenceMultipliesAgeAndSpreadFactors()
	{
		RankingSettings rs = settings().maxStaleness(Duration.ofMinutes(30)).build();
		MarketSnapshot s = snapshot(meta(null), price(1_000_000, 950_000, 900),
			hours(ID, vols(5000), vols(5000), 1_000_000, 987_500), false, false);
		assertEquals(0.75 * 0.5, single(s, rs).getConfidence(), EPS);
	}

	@Test
	public void spreadAverageIsWeightedByVolume()
	{
		// hour 0 carries nearly all volume with a 12,500 spread; the other hours have a huge spread
		List<HourlyVolumes> hrs = new ArrayList<>();
		hrs.add(new HourlyVolumes(HOUR_BASE,
			Map.of(ID, new VolumeWindow(1_000_000.0, 99_700L, 987_500.0, 99_700L))));
		for (int i = 1; i < 4; i++)
		{
			hrs.add(new HourlyVolumes(HOUR_BASE - 3600L * i,
				Map.of(ID, new VolumeWindow(1_000_000.0, 100L, 900_000.0, 100L))));
		}
		Opportunity o = single(snapshot(meta(null), price(1_000_000, 950_000, 0), hrs, false, false),
			settings().build());
		// weighted avg spread = 1,000,000 - 987,237.5 = 12,762.5 -> factor 2 * 12,762.5 / 50,000
		assertEquals(2 * 12_762.5 / 50_000.0, o.getConfidence(), 1e-6);
	}

	@Test
	public void confidenceAlwaysInZeroExclusiveToOne()
	{
		Random rnd = new Random(7);
		Map<Integer, ItemMeta> items = new HashMap<>();
		Map<Integer, PricePoint> latest = new HashMap<>();
		Map<Integer, VolumeWindow> windows = new HashMap<>();
		for (int id = 100; id < 140; id++)
		{
			long low = 1_000 + rnd.nextInt(5_000_000);
			long high = low + low / 20 + rnd.nextInt(100_000);
			long age = rnd.nextInt(3_000);
			items.put(id, new ItemMeta(id, "Item " + id, rnd.nextBoolean() ? null : 1 + rnd.nextInt(1000), false));
			latest.put(id, new PricePoint(high, NOW_SEC - age, low, NOW_SEC - age));
			windows.put(id, new VolumeWindow((double) high, 1_000L + rnd.nextInt(5_000),
				(double) (low + rnd.nextInt(50_000)), 1_000L + rnd.nextInt(5_000)));
		}
		List<HourlyVolumes> hrs = new ArrayList<>();
		for (int i = 0; i < 4; i++)
		{
			hrs.add(new HourlyVolumes(HOUR_BASE - 3600L * i, windows));
		}
		MarketSnapshot s = MarketSnapshot.of(items, latest, hrs, NOW, null, false, false);
		RankingSettings rs = settings().capital(2_000_000_000L).minVolume4h(0).build();
		for (Opportunity o : engine().rank(s, rs, Map.of(), NOW))
		{
			assertTrue(o.getItem().getName(), o.getConfidence() > 0.0 && o.getConfidence() <= 1.0);
		}
	}

	// ---- part 2: multi-item helpers ------------------------------------------------------

	private static final class Spec
	{
		final int id;
		final String name;
		final boolean members;
		final long low;
		final long high;
		final long volPerHour;

		Spec(int id, String name, boolean members, long low, long high, long volPerHour)
		{
			this.id = id;
			this.name = name;
			this.members = members;
			this.low = low;
			this.high = high;
			this.volPerHour = volPerHour;
		}
	}

	private static Spec spec(int id, String name, boolean members, long low, long high, long volPerHour)
	{
		return new Spec(id, name, members, low, high, volPerHour);
	}

	/** Fresh, live snapshot; every item has no buy limit and an average spread equal to its current spread. */
	private static MarketSnapshot market(List<Spec> specs)
	{
		Map<Integer, ItemMeta> items = new HashMap<>();
		Map<Integer, PricePoint> latest = new HashMap<>();
		Map<Integer, VolumeWindow> windows = new HashMap<>();
		for (Spec s : specs)
		{
			items.put(s.id, new ItemMeta(s.id, s.name, null, s.members));
			latest.put(s.id, price(s.high, s.low, 0));
			windows.put(s.id, new VolumeWindow((double) s.high, s.volPerHour, (double) s.low, s.volPerHour));
		}
		List<HourlyVolumes> hrs = new ArrayList<>();
		for (int i = 0; i < 4; i++)
		{
			hrs.add(new HourlyVolumes(HOUR_BASE - 3600L * i, windows));
		}
		return MarketSnapshot.of(items, latest, hrs, NOW, null, false, false);
	}

	private static List<Integer> ids(List<Opportunity> list)
	{
		return list.stream().map(o -> o.getItem().getId()).collect(Collectors.toList());
	}

	// Default settings: capital 100M / 8 slots = 12.5M per slot, fillShare 0.10, no buy limits.
	// A: profit 78,  ROI 0.078,  volume4h 40,000,  fill 4,000,  potential 312,000   (members)
	// B: profit 584, ROI 0.0584, volume4h 4,000,   fill 400,    potential 233,600   (F2P)
	// C: profit 3,   ROI 0.03,   volume4h 400,000, fill 40,000, potential 120,000   (F2P)
	// D: profit 254, ROI 0.127,  volume4h 2,000,   fill 200,    potential 50,800    (members)
	private static List<Spec> four()
	{
		return List.of(
			spec(101, "Item A", true, 1_000, 1_100, 10_000),
			spec(102, "Item B", false, 10_000, 10_800, 1_000),
			spec(103, "Item C", false, 100, 105, 100_000),
			spec(104, "Item D", true, 2_000, 2_300, 500));
	}

	private static List<Integer> rankIds(RankingSettings rs)
	{
		return ids(rank(market(four()), rs));
	}

	private static Set<Integer> rankIdSet(RankingSettings rs)
	{
		return new HashSet<>(rankIds(rs));
	}

	// ---- filters -------------------------------------------------------------------------

	@Test
	public void minAndMaxPriceApplyToLowInclusive()
	{
		assertEquals(Set.of(102, 104), rankIdSet(settings().minPrice(2_000).build()));
		assertEquals(Set.of(101, 103), rankIdSet(settings().maxPrice(1_000).build()));
		assertEquals(Set.of(104), rankIdSet(settings().minPrice(2_000).maxPrice(9_999).build()));
	}

	@Test
	public void zeroPriceBoundsMeanOff()
	{
		assertEquals(4, rankIds(settings().minPrice(0).maxPrice(0).build()).size());
	}

	@Test
	public void minVolume4hExcludesBelowAndKeepsEqual()
	{
		assertEquals(Set.of(101, 102, 103), rankIdSet(settings().minVolume4h(4_000).build()));
		assertEquals(Set.of(101, 103), rankIdSet(settings().minVolume4h(4_001).build()));
	}

	@Test
	public void minRoiExcludesLowerRoi()
	{
		assertEquals(Set.of(101, 102, 104), rankIdSet(settings().minRoi(0.05).build()));
	}

	@Test
	public void membershipFilters()
	{
		assertEquals(Set.of(101, 104),
			rankIdSet(settings().membership(RankingSettings.Membership.MEMBERS).build()));
		assertEquals(Set.of(102, 103),
			rankIdSet(settings().membership(RankingSettings.Membership.F2P).build()));
		assertEquals(4, rankIds(settings().membership(RankingSettings.Membership.ALL).build()).size());
	}

	@Test
	public void minRoiAndF2pKeepOnlyF2pRowsAboveRoi()
	{
		RankingSettings rs = settings().minRoi(0.02).membership(RankingSettings.Membership.F2P).build();
		List<Opportunity> r = rank(market(four()), rs);
		assertEquals(Set.of(102, 103), new HashSet<>(ids(r)));
		for (Opportunity o : r)
		{
			assertFalse(o.getItem().isMembers());
			assertTrue(o.getRoi() >= 0.02);
		}
		// a higher bound drops the F2P row below it, and members rows never come back
		assertEquals(List.of(102),
			rankIds(settings().minRoi(0.04).membership(RankingSettings.Membership.F2P).build()));
	}

	@Test
	public void hiddenNamesMatchCaseInsensitivelyAndExactly()
	{
		assertEquals(Set.of(102, 103, 104), rankIdSet(settings().hiddenNames(Set.of("item a")).build()));
		assertEquals(Set.of(103, 104), rankIdSet(settings().hiddenNames(Set.of("ITEM A", "item b")).build()));
		assertEquals("partial names do not match", 4, rankIds(settings().hiddenNames(Set.of("item")).build()).size());
	}

	// ---- sorting -------------------------------------------------------------------------

	@Test
	public void sortsDescendingByEachKey()
	{
		assertEquals(List.of(101, 102, 103, 104), rankIds(settings().sort(RankingSettings.SortKey.SCORE).build()));
		assertEquals(List.of(104, 101, 102, 103), rankIds(settings().sort(RankingSettings.SortKey.ROI).build()));
		assertEquals(List.of(102, 104, 101, 103),
			rankIds(settings().sort(RankingSettings.SortKey.PROFIT_PER_UNIT).build()));
		assertEquals(List.of(103, 101, 102, 104), rankIds(settings().sort(RankingSettings.SortKey.VOLUME).build()));
	}

	@Test
	public void returnsAtMostTopNRowsHighestFirst()
	{
		List<Spec> specs = new ArrayList<>();
		for (int i = 0; i < 60; i++)
		{
			// same prices; volume (hence qty and score) grows with i
			specs.add(spec(1_000 + i, "Many " + i, false, 1_000, 1_100, 1_000 + 100L * i));
		}
		List<Opportunity> r = rank(market(specs), settings().build());
		assertEquals(50, RankingSettings.TOP_N);
		assertEquals(RankingSettings.TOP_N, r.size());
		assertEquals(1_059, r.get(0).getItem().getId());
		assertEquals(1_010, r.get(49).getItem().getId());
		for (int i = 1; i < r.size(); i++)
		{
			assertTrue(r.get(i - 1).getScore() >= r.get(i).getScore());
		}
	}

	// ---- tie shuffle (FR-018) ------------------------------------------------------------

	@Test
	public void equalScoresAreShuffledPerSeedWhileOthersKeepOrder()
	{
		// Tie 1 and Tie 2 are identical (equal score); High scores higher, Low lower
		MarketSnapshot s = market(List.of(
			spec(201, "Tie 1", false, 1_000, 1_100, 1_000),
			spec(202, "Tie 2", false, 1_000, 1_100, 1_000),
			spec(203, "High", false, 1_000, 1_100, 5_000),
			spec(204, "Low", false, 1_000, 1_100, 100)));
		RankingSettings rs = settings().minVolume4h(0).build();

		Set<List<Integer>> orders = new HashSet<>();
		for (long seed = 0; seed < 20; seed++)
		{
			List<Integer> first = ids(new OpportunityEngine(new Random(seed)).rank(s, rs, Map.of(), NOW));
			List<Integer> again = ids(new OpportunityEngine(new Random(seed)).rank(s, rs, Map.of(), NOW));
			assertEquals("same seed, same order", first, again);
			assertEquals(4, first.size());
			assertEquals(Integer.valueOf(203), first.get(0));
			assertEquals(Integer.valueOf(204), first.get(3));
			orders.add(first);
		}
		assertEquals("both tie orders occur across seeds",
			Set.of(List.of(203, 201, 202, 204), List.of(203, 202, 201, 204)), orders);
	}

	// ---- empty results -------------------------------------------------------------------

	@Test
	public void noFreeSlotsGivesEmptyList()
	{
		assertTrue(rankIds(settings().freeSlots(0).build()).isEmpty());
	}

	@Test
	public void zeroCapitalGivesEmptyList()
	{
		assertTrue(rankIds(settings().capital(0).build()).isEmpty());
	}

	@Test
	public void capitalSourceNoneGivesEmptyList()
	{
		assertTrue(rankIds(settings().capitalSource(RankingSettings.CapitalSource.NONE).build()).isEmpty());
	}

	// ---- emptyReason (checked in order) --------------------------------------------------

	@Test
	public void emptySnapshotIsNoDataBeforeAnythingElse()
	{
		RankingSettings rs = settings().freeSlots(0).capital(0)
			.capitalSource(RankingSettings.CapitalSource.NONE).build();
		assertEquals(OpportunityEngine.EmptyReason.NO_DATA, OpportunityEngine.emptyReason(MarketSnapshot.EMPTY, rs));
	}

	@Test
	public void noSlotsIsCheckedBeforeCapital()
	{
		RankingSettings rs = settings().freeSlots(0).capital(0)
			.capitalSource(RankingSettings.CapitalSource.NONE).build();
		assertEquals(OpportunityEngine.EmptyReason.NO_SLOTS, OpportunityEngine.emptyReason(market(four()), rs));
	}

	@Test
	public void capitalSourceNoneIsNoCapitalEvenWithZeroCapital()
	{
		MarketSnapshot s = market(four());
		assertEquals(OpportunityEngine.EmptyReason.NO_CAPITAL, OpportunityEngine.emptyReason(s,
			settings().capitalSource(RankingSettings.CapitalSource.NONE).build()));
		assertEquals(OpportunityEngine.EmptyReason.NO_CAPITAL, OpportunityEngine.emptyReason(s,
			settings().capital(0).capitalSource(RankingSettings.CapitalSource.NONE).build()));
	}

	@Test
	public void zeroCapitalIsCapitalTooLow()
	{
		assertEquals(OpportunityEngine.EmptyReason.CAPITAL_TOO_LOW,
			OpportunityEngine.emptyReason(market(four()), settings().capital(0).build()));
	}

	@Test
	public void capitalPerSlotBelowEveryLowIsCapitalTooLow()
	{
		MarketSnapshot s = market(four()); // cheapest low is 100
		// 799 / 8 = 99 < 100
		assertEquals(OpportunityEngine.EmptyReason.CAPITAL_TOO_LOW,
			OpportunityEngine.emptyReason(s, settings().capital(799).build()));
		// 800 / 8 = 100: affordable, so the reason is the filters
		assertEquals(OpportunityEngine.EmptyReason.FILTERED,
			OpportunityEngine.emptyReason(s, settings().capital(800).build()));
	}

	@Test
	public void otherwiseFiltered()
	{
		assertEquals(OpportunityEngine.EmptyReason.FILTERED,
			OpportunityEngine.emptyReason(market(four()), settings().minRoi(0.9).build()));
	}

	// ---- evaluate (single item, no exclusions) -------------------------------------------

	private static Optional<Opportunity> evaluate(int id, MarketSnapshot s, RankingSettings rs)
	{
		return engine().evaluate(id, s, rs, Map.of(), NOW);
	}

	@Test
	public void evaluateKeepsConfidenceInUnitRangeForInvertedSpread()
	{
		MarketSnapshot s = snapshot(meta(null), price(900_000, 950_000, 0),
			hours(ID, vols(5000), vols(5000), 1_000_000, 950_000), false, false);
		Opportunity o = evaluate(ID, s, settings().build()).orElseThrow(AssertionError::new);
		assertTrue("confidence " + o.getConfidence(), o.getConfidence() > 0 && o.getConfidence() <= 1.0);
	}

	@Test
	public void evaluateMatchesRankForRankedItems()
	{
		MarketSnapshot s = market(four());
		RankingSettings rs = settings().build();
		List<Opportunity> ranked = rank(s, rs);
		assertEquals(4, ranked.size());
		for (Opportunity r : ranked)
		{
			Opportunity e = evaluate(r.getItem().getId(), s, rs).orElseThrow(AssertionError::new);
			String n = r.getItem().getName();
			assertEquals(n, r.getItem(), e.getItem());
			assertEquals(n, r.getBuyAt(), e.getBuyAt());
			assertEquals(n, r.getSellAt(), e.getSellAt());
			assertEquals(n, r.getTax(), e.getTax());
			assertEquals(n, r.getProfitPerUnit(), e.getProfitPerUnit());
			assertEquals(n, r.getRoi(), e.getRoi(), EPS);
			assertEquals(n, r.getVolume4h(), e.getVolume4h());
			assertEquals(n, r.getExpectedFill(), e.getExpectedFill());
			assertEquals(n, r.getRemainingLimit(), e.getRemainingLimit());
			assertEquals(n, r.getRecommendedQty(), e.getRecommendedQty());
			assertEquals(n, r.getPotentialProfit(), e.getPotentialProfit());
			assertEquals(n, r.getAgeSeconds(), e.getAgeSeconds());
			assertEquals(n, r.isStale(), e.isStale());
			assertEquals(n, r.getConfidence(), e.getConfidence(), EPS);
			assertEquals(n, r.getScore(), e.getScore(), EPS);
		}
	}

	@Test
	public void evaluateUsesBoughtInWindowLikeRank()
	{
		MarketSnapshot s = snapshot(meta(500), price(1_100, 1_000, 0),
			hours(ID, vols(1000), vols(1000), 1_100, 1_000), false, false);
		RankingSettings rs = settings().capital(8_000_000).fillShare(1.0).build();
		Map<Integer, Integer> bought = Map.of(ID, 300);
		Opportunity r = engine().rank(s, rs, bought, NOW).get(0);
		Opportunity e = engine().evaluate(ID, s, rs, bought, NOW).orElseThrow(AssertionError::new);
		assertEquals(Long.valueOf(200), e.getRemainingLimit());
		assertEquals(r.getRecommendedQty(), e.getRecommendedQty());
		assertEquals(r.getScore(), e.getScore(), EPS);
	}

	@Test
	public void evaluateReturnsValueForItemExcludedByFilters()
	{
		MarketSnapshot s = market(four());
		RankingSettings rs = settings().minRoi(0.9).minPrice(5_000).hiddenNames(Set.of("item a"))
			.membership(RankingSettings.Membership.F2P).build();
		assertTrue(rank(s, rs).isEmpty());
		Opportunity a = evaluate(101, s, rs).orElseThrow(AssertionError::new);
		assertEquals(1_000, a.getBuyAt());
		assertEquals(1_100, a.getSellAt());
		assertEquals(78, a.getProfitPerUnit());
		assertEquals(0.078, a.getRoi(), EPS);
		assertEquals(40_000, a.getVolume4h());
		assertTrue(evaluate(104, s, rs).isPresent());
	}

	@Test
	public void evaluateReturnsValueForStaleItemRankExcludes()
	{
		RankingSettings rs = settings().maxStaleness(Duration.ofMinutes(30)).build();
		MarketSnapshot s = base(1801, false, false);
		assertTrue(rank(s, rs).isEmpty());
		Opportunity o = evaluate(ID, s, rs).orElseThrow(AssertionError::new);
		assertEquals(1801, o.getAgeSeconds());
		assertTrue(o.isStale());
		assertEquals(0.5, o.getConfidence(), EPS);
		assertEquals(30_000, o.getProfitPerUnit());
	}

	@Test
	public void evaluateReturnsValueForNonPositiveProfit()
	{
		List<HourlyVolumes> h = hours(ID, vols(5000), vols(5000), 1_000_000, 990_000);
		// tax 20,000 on 1,000,000 -> profit -10,000
		MarketSnapshot s = snapshot(meta(null), price(1_000_000, 990_000, 0), h, false, false);
		assertTrue(rank(s, settings().build()).isEmpty());
		Opportunity o = evaluate(ID, s, settings().build()).orElseThrow(AssertionError::new);
		assertEquals(20_000, o.getTax());
		assertEquals(-10_000, o.getProfitPerUnit());
		assertTrue(o.getRoi() < 0);
	}

	@Test
	public void evaluateReturnsValueWhenQtyIsZero()
	{
		RankingSettings rs = settings().capital(1).build();
		MarketSnapshot s = base(0, false, false);
		assertTrue(rank(s, rs).isEmpty());
		Opportunity o = evaluate(ID, s, rs).orElseThrow(AssertionError::new);
		assertEquals(0, o.getRecommendedQty());
		assertEquals(0, o.getPotentialProfit());
		assertEquals(30_000, o.getProfitPerUnit());
	}

	@Test
	public void evaluateIsEmptyWithoutItemMeta()
	{
		MarketSnapshot s = snapshot(null, price(1_000_000, 950_000, 0),
			hours(ID, vols(5000), vols(5000), 1_000_000, 950_000), false, false);
		assertFalse(evaluate(ID, s, settings().build()).isPresent());
	}

	@Test
	public void evaluateIsEmptyWhenEitherPriceSideIsNull()
	{
		List<HourlyVolumes> h = hours(ID, vols(5000), vols(5000), 1_000_000, 950_000);
		PricePoint noHigh = new PricePoint(null, null, 950_000L, NOW_SEC);
		PricePoint noLow = new PricePoint(1_000_000L, NOW_SEC, null, null);
		assertFalse(evaluate(ID, snapshot(meta(null), noHigh, h, false, false), settings().build()).isPresent());
		assertFalse(evaluate(ID, snapshot(meta(null), noLow, h, false, false), settings().build()).isPresent());
	}

	@Test
	public void evaluateIsEmptyWithoutAnyPriceForTheItem()
	{
		MarketSnapshot s = snapshot(meta(null), null, hours(ID, vols(5000), vols(5000), 1, 1), false, false);
		assertFalse(evaluate(ID, s, settings().build()).isPresent());
		assertFalse(evaluate(999, market(four()), settings().build()).isPresent());
	}

	@Test
	public void fullSnapshotRanksUnder50ms()
	{
		MarketSnapshot snap = Fixtures.fullSnapshot(NOW);
		long latest = snap.getLatest().values().stream()
			.flatMap(p -> java.util.stream.Stream.of(p.getHighTime(), p.getLowTime()))
			.filter(java.util.Objects::nonNull)
			.mapToLong(Long::longValue).max().orElseThrow();
		Instant now = Instant.ofEpochSecond(latest);
		RankingSettings s = RankingSettings.builder()
			.capital(10_000_000L)
			.capitalSource(RankingSettings.CapitalSource.MANUAL)
			.freeSlots(8)
			.build();
		OpportunityEngine e = engine();

		e.rank(snap, s, Map.of(), now); // warm-up
		long start = System.nanoTime();
		List<Opportunity> result = e.rank(snap, s, Map.of(), now);
		long elapsedMs = (System.nanoTime() - start) / 1_000_000;

		assertFalse(result.isEmpty());
		assertTrue("rank took " + elapsedMs + " ms", elapsedMs < 50);
	}
}
