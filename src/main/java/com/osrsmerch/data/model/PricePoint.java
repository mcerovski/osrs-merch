package com.osrsmerch.data.model;

import lombok.Value;

/**
 * Latest price snapshot. Either side may be null.
 * {@code high} is the instant-buy price (flipper's sell target);
 * {@code low} is the instant-sell price (flipper's buy target).
 */
@Value
public class PricePoint
{
	Long high;
	Long highTime;
	Long low;
	Long lowTime;
}
