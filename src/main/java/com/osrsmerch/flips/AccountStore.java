package com.osrsmerch.flips;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Persisted per-account data (contracts/account-store.md). Plain mutable fields for Gson; times are
 * {@link Instant} in memory and epoch seconds in JSON (adapter registered by FlipStore). Not thread-safe:
 * mutate on the executor only.
 */
@Data
public class AccountStore
{
	public static final int SCHEMA_VERSION = 1;
	public static final int SLOT_COUNT = 8;

	private int schemaVersion = SCHEMA_VERSION;
	/** Null/absent = use detected capital. */
	private Long manualCapital;
	/** Exactly {@link #SLOT_COUNT} entries; null = empty/unknown. */
	private List<SlotState> slots = emptySlots();
	/** FIFO per item = list order filtered by itemId. */
	private List<BuyLot> openLots = new ArrayList<>();
	/** Append-only, ascending sellTime. */
	private List<Flip> flips = new ArrayList<>();
	private List<LimitWindow> limitWindows = new ArrayList<>();
	/** Ordered, unique item ids. */
	private List<Integer> favourites = new ArrayList<>();
	/** Gp per unit after tax, > 0; key must be a favourite. */
	private Map<Integer, Long> thresholds = new LinkedHashMap<>();

	public static AccountStore empty()
	{
		return new AccountStore();
	}

	private static List<SlotState> emptySlots()
	{
		List<SlotState> list = new ArrayList<>(SLOT_COUNT);
		for (int i = 0; i < SLOT_COUNT; i++)
		{
			list.add(null);
		}
		return list;
	}

	/** Deep copy; {@link Flip} is immutable so it is shared. */
	public AccountStore copy()
	{
		AccountStore c = new AccountStore();
		c.schemaVersion = schemaVersion;
		c.manualCapital = manualCapital;
		c.slots = new ArrayList<>(SLOT_COUNT);
		for (SlotState s : slots)
		{
			c.slots.add(s == null ? null : s.copy());
		}
		c.openLots = new ArrayList<>(openLots.size());
		for (BuyLot l : openLots)
		{
			c.openLots.add(l.copy());
		}
		c.flips = new ArrayList<>(flips);
		c.limitWindows = new ArrayList<>(limitWindows.size());
		for (LimitWindow w : limitWindows)
		{
			c.limitWindows.add(w.copy());
		}
		c.favourites = new ArrayList<>(favourites);
		c.thresholds = new LinkedHashMap<>(thresholds);
		return c;
	}

	/** Last known state of one GE slot. */
	@Data
	@NoArgsConstructor
	@AllArgsConstructor
	public static class SlotState
	{
		private int itemId;
		private OfferUpdate.Side side;
		private OfferUpdate.State state;
		private long price;
		private int totalQuantity;
		private int filled;
		private long spent;

		public SlotState copy()
		{
			return new SlotState(itemId, side, state, price, totalQuantity, filled, spent);
		}
	}

	/** Open buy lot; {@code remaining > 0}, {@code cost} = gp paid for the remaining units. */
	@Data
	@NoArgsConstructor
	@AllArgsConstructor
	public static class BuyLot
	{
		private int itemId;
		private int remaining;
		private long cost;
		private Instant time;

		public BuyLot copy()
		{
			return new BuyLot(itemId, remaining, cost, time);
		}
	}

	/** Buy-limit window; open while {@code now < start + 4h}. */
	@Data
	@NoArgsConstructor
	@AllArgsConstructor
	public static class LimitWindow
	{
		private int itemId;
		private Instant start;
		private int bought;

		public LimitWindow copy()
		{
			return new LimitWindow(itemId, start, bought);
		}
	}
}
