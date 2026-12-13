package com.osrsmerch.ui;

import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.Timeseries;
import com.osrsmerch.data.model.Timeseries.TimeseriesPoint;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import net.runelite.client.game.ItemManager;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;
import net.runelite.client.util.QuantityFormatter;

/**
 * Item detail view shown in place of the opportunity list: header, favourite toggle, margin
 * threshold and four sparklines. Renders values only; all callbacks are forwarded to the owner.
 * All methods must be called on the EDT.
 */
public class ItemDetailPanel extends JPanel
{
	private static final int CHART_HEIGHT = 50;
	private static final Color HIGH_COLOR = new Color(90, 200, 120);
	private static final Color LOW_COLOR = new Color(220, 120, 90);
	private static final Color VOLUME_COLOR = new Color(110, 150, 220);

	private final ItemManager itemManager;
	private final Consumer<Boolean> onFavouriteToggled;
	private final Consumer<Long> onThresholdChanged;

	private final JLabel name = new JLabel();
	private final JLabel prices = small();
	private final JLabel profit = small();
	private final JCheckBox favourite = new JCheckBox("Favourite");
	private final JTextField threshold = new JTextField();
	private final JPanel charts = new JPanel();
	private final JLabel message = new JLabel("", SwingConstants.CENTER);
	private final Sparkline price24 = new Sparkline(false);
	private final Sparkline volume24 = new Sparkline(true);
	private final Sparkline price1y = new Sparkline(false);
	private final Sparkline volume1y = new Sparkline(true);

	private String committedThreshold = "";

	/**
	 * @param onBack             back button clicked
	 * @param onFavouriteToggled receives the new favourite state
	 * @param onThresholdChanged receives the margin threshold in gp, or null when cleared
	 */
	public ItemDetailPanel(ItemManager itemManager, Runnable onBack, Consumer<Boolean> onFavouriteToggled,
		Consumer<Long> onThresholdChanged)
	{
		this.itemManager = itemManager;
		this.onFavouriteToggled = onFavouriteToggled;
		this.onThresholdChanged = onThresholdChanged;
		setLayout(new BorderLayout(0, 4));
		setBackground(ColorScheme.DARK_GRAY_COLOR);

		JButton back = new JButton("< Back");
		back.setFocusable(false);
		back.addActionListener(e -> onBack.run());

		name.setForeground(Color.WHITE);
		name.setFont(FontManager.getRunescapeBoldFont());
		favourite.setFocusable(false);
		favourite.setOpaque(false);
		favourite.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		favourite.addActionListener(e -> this.onFavouriteToggled.accept(favourite.isSelected()));

		threshold.setToolTipText("Margin alert threshold in gp (e.g. 500, 2k). Empty = none.");
		threshold.addActionListener(e -> commitThreshold());
		threshold.addFocusListener(new FocusAdapter()
		{
			@Override
			public void focusLost(FocusEvent e)
			{
				commitThreshold();
			}
		});
		JPanel thresholdRow = new JPanel(new BorderLayout(4, 0));
		thresholdRow.setOpaque(false);
		JLabel thresholdLabel = small();
		thresholdLabel.setText("Alert margin (gp)");
		thresholdRow.add(thresholdLabel, BorderLayout.WEST);
		thresholdRow.add(threshold, BorderLayout.CENTER);

		JPanel header = new JPanel();
		header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
		header.setOpaque(false);
		header.add(back);
		header.add(name);
		header.add(prices);
		header.add(profit);
		header.add(favourite);
		header.add(thresholdRow);

		charts.setLayout(new BoxLayout(charts, BoxLayout.Y_AXIS));
		charts.setOpaque(false);
		message.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		message.setBorder(BorderFactory.createEmptyBorder(20, 5, 20, 5));

		add(header, BorderLayout.NORTH);
		add(charts, BorderLayout.CENTER);
		showLoading();
	}

	/** Bind the header to an item. Charts keep their current state until a show* call. */
	public void showItem(ItemMeta item, long buyAt, long sellAt, long profitPerUnit, boolean isFavourite,
		Long marginThreshold)
	{
		name.setText(item.getName());
		itemManager.getImage(item.getId()).addTo(name);
		prices.setText("Buy " + gp(buyAt) + " / Sell " + gp(sellAt));
		profit.setText("Profit/unit " + gp(profitPerUnit) + " gp");
		favourite.setSelected(isFavourite);
		committedThreshold = marginThreshold == null ? "" : String.valueOf(marginThreshold);
		threshold.setText(committedThreshold);
		threshold.setBorder(null);
	}

	public void showLoading()
	{
		showMessage("Loading history...");
	}

	public void showUnavailable()
	{
		showMessage("History unavailable");
	}

	/** 24 h charts from the 5 minute series, 1 y charts from the daily series. */
	public void showHistory(Timeseries fiveMin, Timeseries daily)
	{
		price24.setLines(prices(fiveMin.getPoints(), true), prices(fiveMin.getPoints(), false));
		volume24.setLines(volumes(fiveMin.getPoints()));
		price1y.setLines(prices(daily.getPoints(), true), prices(daily.getPoints(), false));
		volume1y.setLines(volumes(daily.getPoints()));
		charts.removeAll();
		addChart("24 h price (avg high / avg low)", price24);
		addChart("24 h volume", volume24);
		addChart("1 y price (avg high / avg low)", price1y);
		addChart("1 y volume", volume1y);
		charts.revalidate();
		charts.repaint();
	}

	private void showMessage(String text)
	{
		message.setText(text);
		charts.removeAll();
		charts.add(message);
		charts.revalidate();
		charts.repaint();
	}

	private void addChart(String title, Sparkline chart)
	{
		JLabel label = small();
		label.setText(title);
		label.setBorder(BorderFactory.createEmptyBorder(4, 0, 1, 0));
		charts.add(label);
		charts.add(chart);
	}

	private void commitThreshold()
	{
		String text = threshold.getText().trim();
		if (text.equals(committedThreshold))
		{
			threshold.setBorder(null);
			return;
		}
		Long value = null;
		if (!text.isEmpty())
		{
			value = MerchPanel.parseCapital(text);
			if (value == null)
			{
				threshold.setText(committedThreshold);
				threshold.setBorder(BorderFactory.createLineBorder(ColorScheme.PROGRESS_ERROR_COLOR));
				return;
			}
		}
		committedThreshold = text;
		threshold.setBorder(null);
		onThresholdChanged.accept(value);
	}

	/** Null prices become NaN so they render as gaps. */
	static double[] prices(List<TimeseriesPoint> points, boolean high)
	{
		double[] out = new double[points.size()];
		for (int i = 0; i < out.length; i++)
		{
			TimeseriesPoint p = points.get(i);
			Double v = high ? p.getAvgHighPrice() : p.getAvgLowPrice();
			out[i] = v == null ? Double.NaN : v;
		}
		return out;
	}

	static double[] volumes(List<TimeseriesPoint> points)
	{
		double[] out = new double[points.size()];
		for (int i = 0; i < out.length; i++)
		{
			out[i] = points.get(i).getHighVolume() + points.get(i).getLowVolume();
		}
		return out;
	}

	private static String gp(long value)
	{
		return QuantityFormatter.formatNumber(value);
	}

	private static JLabel small()
	{
		JLabel l = new JLabel();
		l.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
		l.setFont(FontManager.getRunescapeSmallFont());
		return l;
	}

	/**
	 * Minimal Java2D chart: one or more NaN-gapped series drawn as lines, or a single series as
	 * bars. Series share one vertical scale.
	 */
	static class Sparkline extends JComponent
	{
		private final boolean bars;
		private List<double[]> series = new ArrayList<>();

		Sparkline(boolean bars)
		{
			this.bars = bars;
			setOpaque(false);
		}

		void setLines(double[]... lines)
		{
			series = List.of(lines);
			repaint();
		}

		@Override
		public Dimension getPreferredSize()
		{
			return new Dimension(OpportunityTable.WIDTH, CHART_HEIGHT);
		}

		@Override
		public Dimension getMaximumSize()
		{
			return new Dimension(Integer.MAX_VALUE, CHART_HEIGHT);
		}

		@Override
		protected void paintComponent(Graphics g)
		{
			Graphics2D g2 = (Graphics2D) g.create();
			try
			{
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				int w = getWidth();
				int h = getHeight();
				g2.setColor(ColorScheme.DARKER_GRAY_COLOR);
				g2.fillRect(0, 0, w, h);
				double[] range = range(series, bars);
				if (range == null)
				{
					return;
				}
				for (int s = 0; s < series.size(); s++)
				{
					g2.setColor(bars ? VOLUME_COLOR : s == 0 ? HIGH_COLOR : LOW_COLOR);
					if (bars)
					{
						drawBars(g2, series.get(s), range, w, h);
					}
					else
					{
						drawLine(g2, series.get(s), range, w, h);
					}
				}
			}
			finally
			{
				g2.dispose();
			}
		}

		private static void drawLine(Graphics2D g2, double[] values, double[] range, int w, int h)
		{
			int prevX = 0;
			int prevY = 0;
			boolean havePrev = false;
			for (int i = 0; i < values.length; i++)
			{
				if (Double.isNaN(values[i]))
				{
					havePrev = false; // gap
					continue;
				}
				int x = x(i, values.length, w);
				int y = y(values[i], range, h);
				if (havePrev)
				{
					g2.drawLine(prevX, prevY, x, y);
				}
				else
				{
					g2.drawLine(x, y, x, y);
				}
				prevX = x;
				prevY = y;
				havePrev = true;
			}
		}

		private static void drawBars(Graphics2D g2, double[] values, double[] range, int w, int h)
		{
			int barW = Math.max(1, w / Math.max(1, values.length));
			for (int i = 0; i < values.length; i++)
			{
				if (Double.isNaN(values[i]))
				{
					continue;
				}
				int top = y(values[i], range, h);
				g2.fillRect(x(i, values.length, w), top, barW, h - 1 - top);
			}
		}

		private static int x(int index, int count, int width)
		{
			return count <= 1 ? 0 : (int) Math.round((width - 1) * (index / (double) (count - 1)));
		}

		private static int y(double value, double[] range, int height)
		{
			return (height - 1) - (int) Math.round(fraction(value, range[0], range[1]) * (height - 1));
		}

		/**
		 * Shared {min, max} over all non-NaN values, or null when there are none. Bars start at 0.
		 */
		static double[] range(List<double[]> series, boolean fromZero)
		{
			double min = Double.POSITIVE_INFINITY;
			double max = Double.NEGATIVE_INFINITY;
			for (double[] values : series)
			{
				for (double v : values)
				{
					if (!Double.isNaN(v))
					{
						min = Math.min(min, v);
						max = Math.max(max, v);
					}
				}
			}
			if (min > max)
			{
				return null;
			}
			return new double[]{fromZero ? Math.min(0, min) : min, max};
		}

		/** Position in [0, 1]; a flat range sits mid-height. */
		static double fraction(double value, double min, double max)
		{
			return max <= min ? 0.5 : (value - min) / (max - min);
		}
	}
}
