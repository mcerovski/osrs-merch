package com.osrsmerch.engine;

import java.util.Set;

/** Grand Exchange sell tax: 2% per item, floored, capped at 5M, zero below 50 gp and for exempt items. */
public final class GeTax
{
	public static final int RATE_PERCENT = 2;
	public static final long MIN_TAXED_PRICE = 50;
	public static final long CAP = 5_000_000;

	private static final Set<Integer> EXEMPT_IDS = Set.of(
		13190,
		3008, 3010, 3012, 3014,
		882, 884, 886,
		806, 807, 808,
		558,
		365, 2309, 1891, 2140, 2142, 347, 379, 355, 2327, 351, 329, 315, 361,
		8011, 8010, 8009, 28790, 8008, 8007, 8013,
		28824,
		3853, 2552,
		1755, 5325, 1785, 2347, 1733, 233, 5341, 8794, 5329, 5343, 1735, 952, 5331
	);

	private GeTax()
	{
	}

	public static boolean isExempt(int itemId)
	{
		return EXEMPT_IDS.contains(itemId);
	}

	public static long tax(int itemId, long sellPrice)
	{
		if (isExempt(itemId) || sellPrice < MIN_TAXED_PRICE)
		{
			return 0;
		}
		return Math.min(sellPrice * RATE_PERCENT / 100, CAP);
	}
}
