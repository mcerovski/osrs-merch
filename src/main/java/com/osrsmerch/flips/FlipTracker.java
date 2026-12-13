package com.osrsmerch.flips;

import com.osrsmerch.engine.GeTax;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import lombok.Value;

/**
 * Turns GE offer updates into trades, open buy lots and flips (data-model, research R8). Confined to the
 * executor thread; only the published {@link View} is read from other threads.
 */
public class FlipTracker
{
	private static final Duration LIMIT_WINDOW = Duration.ofHours(4);

	private final ZoneId zone;
	private final AtomicReference<View> view = new AtomicReference<>(
		new View(new ProfitSummary(0, 0, 0), Collections.emptyList(), Collections.emptyMap(),
			Collections.emptyList(), Collections.emptyMap()));

	private AccountStore store = AccountStore.empty();
	private Instant sessionStart = Instant.EPOCH;
	/** Latest time seen; drives pruning and the "today" boundary. */
	private Instant now = Instant.EPOCH;

	public FlipTracker(ZoneId zone)
	{
		this.zone = zone;
	}

	public void load(AccountStore store, Instant sessionStart)
	{
		this.store = store;
		this.sessionStart = sessionStart;
		this.now = sessionStart;
		publish();
	}

	/** Session = since the most recent login (FR-034). */
	public void startSession(Instant loginTime)
	{
		this.sessionStart = loginTime;
		publish();
	}

	/** Manual capital of the loaded account (null = use detected capital). */
	public Long getManualCapital()
	{
		return store.getManualCapital();
	}

	/** Returns true when the stored value changed. */
	public boolean setManualCapital(Long capital)
	{
		if (Objects.equals(store.getManualCapital(), capital))
		{
			return false;
		}
		store.setManualCapital(capital);
		return true;
	}

	/** Adds the item as the newest favourite, or removes it together with its threshold. */
	public void toggleFavourite(int itemId)
	{
		if (!store.getFavourites().remove(Integer.valueOf(itemId)))
		{
			store.getFavourites().add(itemId);
		}
		else
		{
			store.getThresholds().remove(itemId);
		}
		publish();
	}

	/**
	 * Sets the after-tax margin alert threshold (gp per unit) of a favourite; null clears it. Returns true
	 * when the stored value changed; non-favourites and {@code gp <= 0} are rejected (false).
	 */
	public boolean setThreshold(int itemId, Long gp)
	{
		if (gp == null)
		{
			if (store.getThresholds().remove(itemId) == null)
			{
				return false;
			}
			publish();
			return true;
		}
		if (gp <= 0 || !store.getFavourites().contains(itemId) || gp.equals(store.getThresholds().get(itemId)))
		{
			return false;
		}
		store.getThresholds().put(itemId, gp);
		publish();
		return true;
	}

	public AccountStore snapshotForSave()
	{
		return store.copy();
	}

	/** Returns true when the stored state changed. */
	public boolean onOffer(OfferUpdate update, Instant now)
	{
		this.now = now;
		int slot = update.getSlot();
		AccountStore.SlotState stored = store.getSlots().get(slot);

		if (update.getState() == OfferUpdate.State.EMPTY)
		{
			if (stored == null)
			{
				return false;
			}
			store.getSlots().set(slot, null);
			publish();
			return true;
		}

		OfferUpdate.Side side = update.side();
		boolean same = stored != null
			&& stored.getItemId() == update.getItemId()
			&& stored.getSide() == side
			&& stored.getPrice() == update.getPrice()
			&& stored.getTotalQuantity() == update.getTotalQuantity();

		Trade trade = null;
		if (same)
		{
			int delta = update.getFilled() - stored.getFilled();
			if (delta > 0)
			{
				trade = new Trade(update.getItemId(), side, delta, update.getSpent() - stored.getSpent(), now);
			}
		}
		else if (!update.isLoginReplay() && update.getFilled() > 0)
		{
			trade = new Trade(update.getItemId(), side, update.getFilled(), update.getSpent(), now);
		}

		AccountStore.SlotState next = new AccountStore.SlotState(update.getItemId(), side, update.getState(),
			update.getPrice(), update.getTotalQuantity(), update.getFilled(), update.getSpent());
		boolean changed = trade != null || !next.equals(stored);
		store.getSlots().set(slot, next);

		if (trade != null)
		{
			apply(trade);
		}
		if (changed)
		{
			publish();
		}
		return changed;
	}

	/** Drops expired limit windows and refreshes the view. */
	public void tick(Instant now)
	{
		this.now = now;
		publish();
	}

	public View view()
	{
		return view.get();
	}

	private void apply(Trade trade)
	{
		if (trade.side == OfferUpdate.Side.BUY)
		{
			store.getOpenLots().add(new AccountStore.BuyLot(trade.itemId, trade.quantity, trade.total, trade.time));
			addToWindow(trade);
		}
		else
		{
			sell(trade);
		}
	}

	private void sell(Trade trade)
	{
		int sellLeft = trade.quantity;
		long totalLeft = trade.total;
		Iterator<AccountStore.BuyLot> it = store.getOpenLots().iterator();
		while (sellLeft > 0 && it.hasNext())
		{
			AccountStore.BuyLot lot = it.next();
			if (lot.getItemId() != trade.itemId)
			{
				continue;
			}
			int q = Math.min(sellLeft, lot.getRemaining());
			long buyTotal = share(lot.getCost(), q, lot.getRemaining());
			long sellTotal = share(totalLeft, q, sellLeft);
			long tax = q * GeTax.tax(trade.itemId, sellTotal / q);
			store.getFlips().add(new Flip(trade.itemId, q, buyTotal, sellTotal, tax,
				sellTotal - tax - buyTotal, lot.getTime(), trade.time));

			sellLeft -= q;
			totalLeft -= sellTotal;
			if (q == lot.getRemaining())
			{
				it.remove();
			}
			else
			{
				lot.setRemaining(lot.getRemaining() - q);
				lot.setCost(lot.getCost() - buyTotal);
			}
		}
	}

	/** Exact split: taking q of r units from x. */
	private static long share(long x, int q, int r)
	{
		return q == r ? x : x * q / r;
	}

	private void addToWindow(Trade trade)
	{
		for (AccountStore.LimitWindow w : store.getLimitWindows())
		{
			if (w.getItemId() == trade.itemId)
			{
				if (trade.time.isBefore(w.getStart().plus(LIMIT_WINDOW)))
				{
					w.setBought(w.getBought() + trade.quantity);
					return;
				}
				w.setStart(trade.time);
				w.setBought(trade.quantity);
				return;
			}
		}
		store.getLimitWindows().add(new AccountStore.LimitWindow(trade.itemId, trade.time, trade.quantity));
	}

	private void publish()
	{
		store.getLimitWindows().removeIf(w -> !now.isBefore(w.getStart().plus(LIMIT_WINDOW)));

		List<ActiveWindow> windows = new ArrayList<>();
		Map<Integer, Integer> bought = new HashMap<>();
		for (AccountStore.LimitWindow w : store.getLimitWindows())
		{
			windows.add(new ActiveWindow(w.getItemId(), w.getBought(), w.getStart().plus(LIMIT_WINDOW)));
			bought.put(w.getItemId(), w.getBought());
		}

		Instant dayStart = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant();
		long session = 0;
		long today = 0;
		long allTime = 0;
		for (Flip f : store.getFlips())
		{
			allTime += f.getProfit();
			if (!f.getSellTime().isBefore(dayStart))
			{
				today += f.getProfit();
			}
			if (!f.getSellTime().isBefore(sessionStart))
			{
				session += f.getProfit();
			}
		}

		view.set(new View(new ProfitSummary(session, today, allTime),
			Collections.unmodifiableList(windows), Collections.unmodifiableMap(bought),
			List.copyOf(store.getFavourites()), Map.copyOf(store.getThresholds())));
	}

	/** Transient fill event; {@code total} is the gp actually paid or received (gross). */
	private static final class Trade
	{
		final int itemId;
		final OfferUpdate.Side side;
		final int quantity;
		final long total;
		final Instant time;

		Trade(int itemId, OfferUpdate.Side side, int quantity, long total, Instant time)
		{
			this.itemId = itemId;
			this.side = side;
			this.quantity = quantity;
			this.total = total;
			this.time = time;
		}
	}

	/** Immutable published snapshot. */
	@Value
	public static class View
	{
		ProfitSummary summary;
		/** Open buy-limit windows only. */
		List<ActiveWindow> windows;
		/** itemId to units bought in its open window. */
		Map<Integer, Integer> boughtInWindow;
		/** Ordered, unique favourite item ids. */
		List<Integer> favourites;
		/** itemId to margin alert threshold (gp per unit after tax); keys are favourites. */
		Map<Integer, Long> thresholds;
	}

	@Value
	public static class ActiveWindow
	{
		int itemId;
		int bought;
		Instant resetsAt;
	}

	/** Gp sums of {@code Flip.profit} by sell time. */
	@Value
	public static class ProfitSummary
	{
		long session;
		long today;
		long allTime;
	}
}
