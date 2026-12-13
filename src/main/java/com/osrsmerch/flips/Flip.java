package com.osrsmerch.flips;

import java.time.Instant;
import lombok.Value;

/** One completed flip: units from a single buy lot matched against a sell. */
@Value
public class Flip
{
	int itemId;
	/** Matched units from one lot. */
	int quantity;
	/** Gp cost of the matched units. */
	long buyTotal;
	/** Gp received for the matched units (gross). */
	long sellTotal;
	/** {@code quantity * GeTax.tax(itemId, sellTotal / quantity)}. */
	long tax;
	/** {@code sellTotal - tax - buyTotal}. */
	long profit;
	Instant buyTime;
	Instant sellTime;

	/** Display only; never used in profit. */
	public long buyUnitPrice()
	{
		return quantity == 0 ? 0 : buyTotal / quantity;
	}

	/** Display only; never used in profit. */
	public long sellUnitPrice()
	{
		return quantity == 0 ? 0 : sellTotal / quantity;
	}
}
