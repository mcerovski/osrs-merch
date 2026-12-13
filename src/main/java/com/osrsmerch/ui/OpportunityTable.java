package com.osrsmerch.ui;

import com.osrsmerch.engine.Opportunity;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingConstants;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.util.QuantityFormatter;

/**
 * List of ranked flip candidates (at most 50 rows). Information only.
 * All methods must be called on the EDT.
 */
public class OpportunityTable extends JPanel
{
	static final int WIDTH = 225;
	private static final int MAX_ROWS = 50;
	private static final Color STALE_TINT = new Color(70, 55, 20);
	private static final Color OFFLINE_TINT = new Color(60, 40, 40);

	private final ItemManager itemManager;
	private final List<Row> rows = new ArrayList<>();

	public OpportunityTable(ItemManager itemManager)
	{
		this.itemManager = itemManager;
		setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
		setBackground(ColorScheme.DARK_GRAY_COLOR);
	}

	@Override
	public Dimension getPreferredSize()
	{
		return new Dimension(WIDTH, super.getPreferredSize().height);
	}

	/**
	 * Replace the list content.
	 *
	 * @param offline true when the snapshot is cached or the last refresh failed; every row is
	 *                tinted and marked "offline"
	 */
	public void update(List<Opportunity> opportunities, boolean offline)
	{
		int count = Math.min(opportunities.size(), MAX_ROWS);
		// Reuse row components across updates; grow the pool only when needed.
		while (rows.size() < count)
		{
			rows.add(new Row());
		}
		removeAll();
		for (int i = 0; i < count; i++)
		{
			Row row = rows.get(i);
			row.bind(opportunities.get(i), offline);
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
		private final JLabel prices = line();
		private final JLabel profit = line();
		private final JLabel detail = line();

		Row()
		{
			setLayout(new GridLayout(4, 1, 0, 1));
			setBorder(BorderFactory.createCompoundBorder(
				BorderFactory.createMatteBorder(0, 0, 1, 0, ColorScheme.DARK_GRAY_COLOR),
				BorderFactory.createEmptyBorder(4, 6, 4, 6)));
			name.setForeground(Color.WHITE);
			name.setFont(FontManager.getRunescapeBoldFont());
			add(name);
			add(prices);
			add(profit);
			add(detail);
		}

		@Override
		public Dimension getMaximumSize()
		{
			return new Dimension(WIDTH, getPreferredSize().height);
		}

		void bind(Opportunity o, boolean offline)
		{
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
			prices.setText("Buy " + stack(o.getBuyAt()) + " → Sell " + stack(o.getSellAt()));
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
