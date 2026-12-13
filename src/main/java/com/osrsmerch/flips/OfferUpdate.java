package com.osrsmerch.flips;

import lombok.Value;

/** Plain-data snapshot of one Grand Exchange offer event, decoupled from RuneLite types. */
@Value
public class OfferUpdate
{
	/** Event slot, 0..7. */
	int slot;
	int itemId;
	State state;
	long price;
	int totalQuantity;
	int filled;
	long spent;
	boolean loginReplay;

	public enum State
	{
		EMPTY, BUYING, BOUGHT, CANCELLED_BUY, SELLING, SOLD, CANCELLED_SELL
	}

	public enum Side
	{
		BUY, SELL
	}

	/** Null for EMPTY. */
	public Side side()
	{
		switch (state)
		{
			case EMPTY:
				return null;
			case BUYING:
			case BOUGHT:
			case CANCELLED_BUY:
				return Side.BUY;
			default:
				return Side.SELL;
		}
	}
}
