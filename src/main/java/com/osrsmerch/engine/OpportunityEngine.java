package com.osrsmerch.engine;

import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import com.osrsmerch.data.model.PricePoint;
import com.osrsmerch.data.model.VolumeWindow;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

/** Ranks flip candidates from a {@link MarketSnapshot}. Pure: no I/O, no shared state beyond the injected Random. */
public class OpportunityEngine
{
	/** Why the ranking is empty, derived from the inputs (not from per-item exclusions). */
	public enum EmptyReason
	{
		NO_DATA, NO_SLOTS, NO_CAPITAL, CAPITAL_TOO_LOW, FILTERED
	}

	private final Random random;

	public OpportunityEngine(Random random)
	{
		this.random = random;
	}

	public List<Opportunity> rank(MarketSnapshot snapshot, RankingSettings settings,
		Map<Integer, Integer> boughtInWindow, Instant now)
	{
		if (settings.getCapitalSource() == RankingSettings.CapitalSource.NONE || settings.getFreeSlots() == 0)
		{
			return List.of();
		}

		final long maxAge = settings.getMaxStaleness().getSeconds();
		final boolean offline = snapshot.isOffline();

		List<Opportunity> candidates = new ArrayList<>();
		for (Integer id : snapshot.getLatest().keySet())
		{
			Opportunity o = evaluate(id, snapshot, settings, boughtInWindow, now).orElse(null);
			if (o == null || isHidden(o.getItem(), settings) || !membershipMatches(o.getItem(), settings))
			{
				continue;
			}
			if (o.getProfitPerUnit() <= 0 || (!offline && o.getAgeSeconds() > maxAge))
			{
				continue;
			}
			if ((settings.getMinPrice() > 0 && o.getBuyAt() < settings.getMinPrice())
				|| (settings.getMaxPrice() > 0 && o.getBuyAt() > settings.getMaxPrice()))
			{
				continue;
			}
			if (o.getRoi() < settings.getMinRoi() || o.getVolume4h() < settings.getMinVolume4h()
				|| o.getRecommendedQty() <= 0)
			{
				continue;
			}
			candidates.add(o);
		}

		Collections.shuffle(candidates, random);
		candidates.sort(comparator(settings.getSort()).reversed());
		return candidates.size() > RankingSettings.TOP_N
			? new ArrayList<>(candidates.subList(0, RankingSettings.TOP_N))
			: candidates;
	}

	/**
	 * Computes the opportunity for one item with no exclusions applied (filters, staleness, profit and quantity
	 * checks belong to {@link #rank}). Empty only when the item has no metadata or either price side is missing.
	 */
	public Optional<Opportunity> evaluate(int itemId, MarketSnapshot snapshot, RankingSettings settings,
		Map<Integer, Integer> boughtInWindow, Instant now)
	{
		ItemMeta meta = snapshot.getItems().get(itemId);
		PricePoint p = snapshot.getLatest().get(itemId);
		if (meta == null || p == null || p.getHigh() == null || p.getLow() == null)
		{
			return Optional.empty();
		}

		final long maxAge = settings.getMaxStaleness().getSeconds();
		final long warnAge = settings.effectiveWarnAge().getSeconds();
		final long capitalPerSlot = settings.getFreeSlots() == 0 ? 0 : settings.getCapital() / settings.getFreeSlots();
		long high = p.getHigh();
		long low = p.getLow();
		long tax = GeTax.tax(itemId, high);
		long profit = high - tax - low;
		long age = ageSeconds(p, now.getEpochSecond());
		double roi = (double) profit / low;

		long highVol = 0;
		long lowVol = 0;
		double highWeighted = 0;
		double lowWeighted = 0;
		for (HourlyVolumes h : snapshot.getHours())
		{
			VolumeWindow w = h.getWindows().get(itemId);
			if (w == null)
			{
				continue;
			}
			highVol += w.getHighVolume();
			lowVol += w.getLowVolume();
			if (w.getAvgHighPrice() != null)
			{
				highWeighted += w.getAvgHighPrice() * w.getHighVolume();
			}
			if (w.getAvgLowPrice() != null)
			{
				lowWeighted += w.getAvgLowPrice() * w.getLowVolume();
			}
		}
		long volume4h = Math.min(highVol, lowVol);

		long expectedFill = (long) Math.floor(volume4h * settings.getFillShare());
		Long remainingLimit = null;
		long qty = Math.min(capitalPerSlot / low, expectedFill);
		if (meta.getBuyLimit() != null)
		{
			remainingLimit = Math.max(0L, (long) meta.getBuyLimit() - boughtInWindow.getOrDefault(itemId, 0));
			qty = Math.min(qty, remainingLimit);
		}
		qty = Math.max(0, qty);

		double confidence = ageFactor(age, maxAge) * spreadFactor(high - low, highVol, lowVol,
			highWeighted, lowWeighted);
		long potentialProfit = qty * profit;
		return Optional.of(new Opportunity(meta, low, high, tax, profit, roi, volume4h, expectedFill,
			remainingLimit, qty, potentialProfit, age, age > warnAge || snapshot.isOffline(), confidence,
			potentialProfit * confidence));
	}

	public static EmptyReason emptyReason(MarketSnapshot snapshot, RankingSettings settings)
	{
		if (snapshot.getItems().isEmpty() || snapshot.getLatest().isEmpty())
		{
			return EmptyReason.NO_DATA;
		}
		if (settings.getFreeSlots() == 0)
		{
			return EmptyReason.NO_SLOTS;
		}
		if (settings.getCapitalSource() == RankingSettings.CapitalSource.NONE)
		{
			return EmptyReason.NO_CAPITAL;
		}
		if (settings.getCapital() == 0)
		{
			return EmptyReason.CAPITAL_TOO_LOW;
		}
		long capitalPerSlot = settings.getCapital() / settings.getFreeSlots();
		long cheapest = Long.MAX_VALUE;
		for (PricePoint p : snapshot.getLatest().values())
		{
			if (p.getLow() != null && p.getLow() < cheapest)
			{
				cheapest = p.getLow();
			}
		}
		return cheapest != Long.MAX_VALUE && capitalPerSlot < cheapest
			? EmptyReason.CAPITAL_TOO_LOW
			: EmptyReason.FILTERED;
	}

	private static boolean isHidden(ItemMeta meta, RankingSettings settings)
	{
		if (settings.getHiddenNames().isEmpty())
		{
			return false;
		}
		return settings.getHiddenNames().stream().anyMatch(n -> n.equalsIgnoreCase(meta.getName()));
	}

	private static boolean membershipMatches(ItemMeta meta, RankingSettings settings)
	{
		switch (settings.getMembership())
		{
			case MEMBERS:
				return meta.isMembers();
			case F2P:
				return !meta.isMembers();
			default:
				return true;
		}
	}

	/** Seconds since the older of the two price times, never negative. A missing time counts as the other side's. */
	private static long ageSeconds(PricePoint p, long nowSec)
	{
		Long t = p.getHighTime() == null ? p.getLowTime()
			: p.getLowTime() == null ? p.getHighTime()
			: Long.valueOf(Math.min(p.getHighTime(), p.getLowTime()));
		return t == null ? Long.MAX_VALUE : Math.max(0, nowSec - t);
	}

	private static double ageFactor(long age, long maxAgeSec)
	{
		return 1.0 - 0.5 * Math.min(age, maxAgeSec) / maxAgeSec;
	}

	private static double spreadFactor(long spread, long highVol, long lowVol, double highWeighted,
		double lowWeighted)
	{
		if (spread <= 0 || highVol <= 0 || lowVol <= 0)
		{
			return 1.0;
		}
		double avgSpread = highWeighted / highVol - lowWeighted / lowVol;
		return avgSpread > 0 ? Math.min(1.0, 2 * avgSpread / spread) : 1.0;
	}

	private static Comparator<Opportunity> comparator(RankingSettings.SortKey key)
	{
		switch (key)
		{
			case ROI:
				return Comparator.comparingDouble(Opportunity::getRoi);
			case PROFIT_PER_UNIT:
				return Comparator.comparingLong(Opportunity::getProfitPerUnit);
			case VOLUME:
				return Comparator.comparingLong(Opportunity::getVolume4h);
			default:
				return Comparator.comparingDouble(Opportunity::getScore);
		}
	}
}
