package com.osrsmerch.engine;

import java.time.Duration;
import java.util.Set;
import lombok.Builder;
import lombok.Value;

/**
 * Immutable inputs to the ranking engine. Out-of-range values throw {@link IllegalArgumentException}
 * when built.
 */
@Value
@Builder
public class RankingSettings
{
	/** Number of opportunities returned; a constant, not a setting. */
	public static final int TOP_N = 50;

	public enum CapitalSource
	{
		MANUAL, DETECTED, NONE
	}

	public enum Membership
	{
		ALL, MEMBERS, F2P
	}

	public enum SortKey
	{
		SCORE, ROI, PROFIT_PER_UNIT, VOLUME
	}

	long capital;
	@Builder.Default
	CapitalSource capitalSource = CapitalSource.NONE;
	boolean bankKnown;
	@Builder.Default
	int freeSlots = 8;
	@Builder.Default
	double fillShare = 0.10;
	/** 0 = no bound; applied to {@code low} (buy-at). */
	long minPrice;
	/** 0 = no bound; applied to {@code low} (buy-at). */
	long maxPrice;
	@Builder.Default
	long minVolume4h = 1_000;
	/** Fraction, not percent. */
	double minRoi;
	@Builder.Default
	Membership membership = Membership.ALL;
	@Builder.Default
	Duration maxStaleness = Duration.ofMinutes(30);
	@Builder.Default
	Duration warnAge = Duration.ofMinutes(10);
	/** Case-insensitive exact item names. */
	@Builder.Default
	Set<String> hiddenNames = Set.of();
	@Builder.Default
	SortKey sort = SortKey.SCORE;

	RankingSettings(long capital, CapitalSource capitalSource, boolean bankKnown, int freeSlots,
		double fillShare, long minPrice, long maxPrice, long minVolume4h, double minRoi,
		Membership membership, Duration maxStaleness, Duration warnAge, Set<String> hiddenNames,
		SortKey sort)
	{
		require(capital >= 0, "capital must be >= 0");
		require(freeSlots >= 0 && freeSlots <= 8, "freeSlots must be in 0..8");
		require(fillShare >= 0.01 && fillShare <= 1.0, "fillShare must be in 0.01..1.00");
		require(minPrice >= 0 && maxPrice >= 0, "minPrice/maxPrice must be >= 0");
		require(minVolume4h >= 0, "minVolume4h must be >= 0");
		require(minRoi >= 0, "minRoi must be >= 0");
		require(maxStaleness != null && maxStaleness.compareTo(Duration.ofMinutes(1)) >= 0,
			"maxStaleness must be >= 1 minute");
		require(warnAge != null && !warnAge.isNegative(), "warnAge must be >= 0");
		require(capitalSource != null && membership != null && sort != null && hiddenNames != null,
			"enums and hiddenNames must not be null");
		this.capital = capital;
		this.capitalSource = capitalSource;
		this.bankKnown = bankKnown;
		this.freeSlots = freeSlots;
		this.fillShare = fillShare;
		this.minPrice = minPrice;
		this.maxPrice = maxPrice;
		this.minVolume4h = minVolume4h;
		this.minRoi = minRoi;
		this.membership = membership;
		this.maxStaleness = maxStaleness;
		this.warnAge = warnAge;
		this.hiddenNames = Set.copyOf(hiddenNames);
		this.sort = sort;
	}

	/** Coin-equivalent value of coins plus platinum tokens (1 token = 1,000 coins). */
	public static long coinValue(long coins, long platinumTokens)
	{
		return coins + 1_000L * platinumTokens;
	}

	/**
	 * Resolves the capital to rank with: a manual value wins; otherwise the sum of the known
	 * inventory/bank values; otherwise 0.
	 */
	public static CapitalResolution resolveCapital(Long manual, Long inventoryValue, Long bankValue)
	{
		if (manual != null)
		{
			return new CapitalResolution(manual, CapitalSource.MANUAL, bankValue != null);
		}
		if (inventoryValue != null || bankValue != null)
		{
			long sum = (inventoryValue == null ? 0 : inventoryValue) + (bankValue == null ? 0 : bankValue);
			return new CapitalResolution(sum, CapitalSource.DETECTED, bankValue != null);
		}
		return new CapitalResolution(0, CapitalSource.NONE, false);
	}

	@Value
	public static class CapitalResolution
	{
		long capital;
		CapitalSource source;
		boolean bankKnown;
	}

	/** Warn age clamped so it never exceeds the staleness limit. */
	public Duration effectiveWarnAge()
	{
		return warnAge.compareTo(maxStaleness) < 0 ? warnAge : maxStaleness;
	}

	private static void require(boolean ok, String message)
	{
		if (!ok)
		{
			throw new IllegalArgumentException(message);
		}
	}
}
