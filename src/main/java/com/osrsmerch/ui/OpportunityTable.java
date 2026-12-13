package com.osrsmerch.ui;

import com.osrsmerch.engine.Opportunity;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import lombok.Value;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.util.QuantityFormatter;

/**
 * Pinned favourites followed by ranked flip candidates (at most 50 ranked rows). Information only.
 * All methods must be called on the EDT.
 */
public class OpportunityTable extends JPanel
{
	static final int WIDTH = 225;
	private static final int MAX_ROWS = 50;
	private static final Color STALE_TINT = new Color(70, 55, 20);
	private static final Color OFFLINE_TINT = new Color(60, 40, 40);

	private static final String STAR_ON = "\u2605";
	private static final String STAR_OFF = "\u2606";
	private static final Color STAR_COLOR = new Color(255, 200, 0);

	/** A pinned favourite; {@code opportunity} is null when the item has no price on one side. */
	@Value
	public static class FavouriteRow
	{
		int itemId;
		String name;
		Opportunity opportunity;
	}

	private final ItemManager itemManager;
	private final Consumer<Integer> onToggleFavourite;
	private final Consumer<Integer> onRowClick;
	private final List<Row> rows = new ArrayList<>();

	/**
	 * @param onToggleFavourite called with the item id when a row's star is clicked
	 * @param onRowClick        called with the item id when a row is clicked
	 */
	public OpportunityTable(ItemManager itemManager, Consumer<Integer> onToggleFavourite,
		Consumer<Integer> onRowClick)
	{
		this.itemManager = itemManager;
		this.onToggleFavourite = onToggleFavourite;
		this.onRowClick = onRowClick;
		setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
		setBackground(ColorScheme.DARK_GRAY_COLOR);
	}

	@Override
	public Dimension getPreferredSize()
	{
		return new Dimension(WIDTH, super.getPreferredSize().height);
	}

	/**
	 * Ranked opportunities with every favourite removed, capped at {@value #MAX_ROWS}. Favourites are
	 * rendered in the pinned section instead, so they never appear twice.
	 */
	static List<Opportunity> withoutFavourites(List<FavouriteRow> favourites, List<Opportunity> ranked)
	{
		Set<Integer> pinned = new HashSet<>();
		for (FavouriteRow f : favourites)
		{
			pinned.add(f.getItemId());
		}
		List<Opportunity> out = new ArrayList<>();
		for (Opportunity o : ranked)
		{
			if (out.size() >= MAX_ROWS)
			{
				break;
			}
			if (!pinned.contains(o.getItem().getId()))
			{
				out.add(o);
			}
		}
		return out;
	}

	/** Title for a favourite whose name is unknown. */
	static String favouriteName(int itemId, String name)
	{
		return name == null || name.isEmpty() ? "Item " + itemId : name;
	}

	/**
	 * Replace the list content: pinned favourites first, then the ranked rows without favourites.
	 *
	 * @param offline true when the snapshot is cached or the last refresh failed; every row is
	 *                tinted and marked "offline"
	 */
	public void update(List<FavouriteRow> favourites, List<Opportunity> ranked, boolean offline)
	{
		List<Opportunity> rest = withoutFavourites(favourites, ranked);
		int count = favourites.size() + rest.size();
		// Reuse row components across updates; grow the pool only when needed.
		while (rows.size() < count)
		{
			rows.add(new Row());
		}
		removeAll();
		int i = 0;
		for (FavouriteRow f : favourites)
		{
			Row row = rows.get(i++);
			if (f.getOpportunity() == null)
			{
				row.bindNoPrice(f.getItemId(), favouriteName(f.getItemId(), f.getName()));
			}
			else
			{
				row.bind(f.getOpportunity(), offline, true);
			}
			add(row);
		}
		for (Opportunity o : rest)
		{
			Row row = rows.get(i++);
			row.bind(o, offline, false);
			add(row);
		}
		revalidate();
		repaint();
	}

	/** Replace the list content with a single message (empty and error states). */
	public void showMessage(String message)
	{
		removeAll();
		JLabel label = new JLabel("<html><div style='text-align:center;width:180px'>" + escape(message)
			+ "</div></html>", SwingConstants.CENTER);
		label.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		label.setBorder(BorderFactory.createEmptyBorder(20, 5, 20, 5));
		label.setAlignmentX(CENTER_ALIGNMENT);
		add(label);
		revalidate();
		repaint();
	}

	private static String escape(String s)
	{
		return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
	}

	private static String gp(long value)
	{
		return QuantityFormatter.formatNumber(value);
	}

	private static String stack(long value)
	{
		return QuantityFormatter.quantityToStackSize(value);
	}

	private static String age(long seconds)
	{
		if (seconds < 60)
		{
			return seconds + "s";
		}
		if (seconds < 3600)
		{
			return (seconds / 60) + "m";
		}
		if (seconds < 86400)
		{
			return (seconds / 3600) + "h";
		}
		return (seconds / 86400) + "d";
	}

	private static JLabel line()
	{
		JLabel l = new JLabel();
		l.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		l.setFont(FontManager.getRunescapeSmallFont());
		return l;
	}

	private final class Row extends JPanel
	{
		private final JLabel name = new JLabel();
		private final JLabel star = new JLabel(STAR_OFF);
		private int itemId;
		private final JLabel prices = line();
		private final JLabel profit = line();
		private final JLabel detail = line();

		Row()
		{
			setLayout(new BorderLayout(0, 2));
			setBorder(BorderFactory.createCompoundBorder(
				BorderFactory.createMatteBorder(0, 0, 1, 0, ColorScheme.DARK_GRAY_COLOR),
				BorderFactory.createEmptyBorder(4, 6, 4, 6)));
			name.setForeground(Color.WHITE);
			name.setFont(FontManager.getRunescapeBoldFont());
			star.setForeground(STAR_COLOR);
			// The RuneScape fonts have no star glyph.
			star.setFont(new Font(Font.DIALOG, Font.PLAIN, 14));
			star.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
			star.setToolTipText("Toggle favourite");
			star.addMouseListener(new MouseAdapter()
			{
				@Override
				public void mousePressed(MouseEvent e)
				{
					onToggleFavourite.accept(itemId);
				}
			});
			JPanel header = new JPanel(new BorderLayout(4, 0));
			header.setOpaque(false);
			header.add(name, BorderLayout.CENTER);
			header.add(star, BorderLayout.EAST);
			MouseAdapter click = new MouseAdapter()
			{
				@Override
				public void mousePressed(MouseEvent e)
				{
					onRowClick.accept(itemId);
				}
			};
			addMouseListener(click);
			header.addMouseListener(click);
			name.addMouseListener(click);
			prices.addMouseListener(click);
			profit.addMouseListener(click);
			detail.addMouseListener(click);
			JPanel lines = new JPanel(new GridLayout(3, 1, 0, 1));
			lines.setOpaque(false);
			lines.addMouseListener(click);
			lines.add(prices);
			lines.add(profit);
			lines.add(detail);
			add(header, BorderLayout.NORTH);
			add(lines, BorderLayout.CENTER);
		}

		@Override
		public Dimension getMaximumSize()
		{
			return new Dimension(OpportunityTable.WIDTH, getPreferredSize().height);
		}

		void bindNoPrice(int id, String title)
		{
			itemId = id;
			star.setText(STAR_ON);
			name.setText(title);
			name.setIcon(null);
			itemManager.getImage(id).addTo(name);
			prices.setText("No price");
			profit.setText("");
			detail.setText("");
			setBackground(ColorScheme.DARKER_GRAY_COLOR);
			setToolTipText(null);
		}

		void bind(Opportunity o, boolean offline, boolean favourite)
		{
			itemId = o.getItem().getId();
			star.setText(favourite ? STAR_ON : STAR_OFF);
			String title = o.getItem().getName();
			if (offline)
			{
				title += " (offline)";
			}
			else if (o.isStale())
			{
				title += " (stale)";
			}
			name.setText(title);
			itemManager.getImage(o.getItem().getId()).addTo(name);
			prices.setText("Buy " + stack(o.getBuyAt()) + " · Sell " + stack(o.getSellAt()));
			profit.setText(gp(o.getProfitPerUnit()) + " gp · "
				+ String.format("%.1f", o.getRoi() * 100) + "% · qty " + stack(o.getRecommendedQty()));
			detail.setText("Potential " + stack(o.getPotentialProfit())
				+ " · Vol " + stack(o.getVolume4h())
				+ " · " + age(o.getAgeSeconds()));
			setBackground(offline ? OFFLINE_TINT : o.isStale() ? STALE_TINT : ColorScheme.DARKER_GRAY_COLOR);
			setToolTipText(tooltip(o, offline));
		}

		private String tooltip(Opportunity o, boolean offline)
		{
			String limit = o.getRemainingLimit() == null ? "unlimited" : gp(o.getRemainingLimit());
			return "<html>" + escape(o.getItem().getName())
				+ "<br>Buy at: " + gp(o.getBuyAt()) + " gp"
				+ "<br>Sell at: " + gp(o.getSellAt()) + " gp"
				+ "<br>GE tax: " + gp(o.getTax()) + " gp"
				+ "<br>Profit/unit: " + gp(o.getProfitPerUnit()) + " gp"
				+ "<br>ROI: " + String.format("%.2f", o.getRoi() * 100) + "%"
				+ "<br>Volume (4h): " + gp(o.getVolume4h())
				+ "<br>Expected fill: " + gp(o.getExpectedFill())
				+ "<br>Remaining buy limit: " + limit
				+ "<br>Recommended qty: " + gp(o.getRecommendedQty())
				+ "<br>Potential profit: " + gp(o.getPotentialProfit()) + " gp"
				+ "<br>Price age: " + age(o.getAgeSeconds())
				+ "<br>Confidence: " + String.format("%.0f", o.getConfidence() * 100) + "%"
				+ "<br>Score: " + String.format("%.2f", o.getScore())
				+ (offline ? "<br>Offline: prices may be outdated" : o.isStale() ? "<br>Stale: prices are old" : "")
				+ "</html>";
		}
	}
}
