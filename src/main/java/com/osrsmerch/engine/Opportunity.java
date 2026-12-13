package com.osrsmerch.engine;

import com.osrsmerch.data.model.ItemMeta;
import lombok.Value;

/** One ranked flip candidate with its computed figures. Plain data, no logic. */
@Value
public class Opportunity
{
	ItemMeta item;
	long buyAt;
	long sellAt;
	long tax;
	long profitPerUnit;
	/** Fraction, not percent. */
	double roi;
	long volume4h;
	long expectedFill;
	/** Null means unlimited. */
	Long remainingLimit;
	long recommendedQty;
	long potentialProfit;
	long ageSeconds;
	boolean stale;
	double confidence;
	double score;
}
