package com.osrsmerch.ui;

import static org.junit.Assert.assertEquals;

import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.engine.Opportunity;
import com.osrsmerch.ui.OpportunityTable.FavouriteRow;
import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JComponent;
import org.junit.Test;

public class OpportunityTableTest
{
	private static Opportunity opp(int id)
	{
		return new Opportunity(new ItemMeta(id, "i" + id, null, true), 1, 2, 0, 1, 0, 0, 0, null, 0, 0, 0,
			false, 0, 0);
	}

	@Test
	public void removesFavouritesFromRanked()
	{
		List<Opportunity> out = OpportunityTable.withoutFavourites(
			List.of(new FavouriteRow(2, "b", null)), List.of(opp(1), opp(2), opp(3)));
		assertEquals(2, out.size());
		assertEquals(1, out.get(0).getItem().getId());
		assertEquals(3, out.get(1).getItem().getId());
	}

	@Test
	public void capsRankedAtFifty()
	{
		List<Opportunity> many = new ArrayList<>();
		for (int i = 0; i < 80; i++)
		{
			many.add(opp(i));
		}
		assertEquals(50, OpportunityTable.withoutFavourites(List.of(), many).size());
	}

	@Test
	public void rowSpansFullPanelWidth() throws Exception
	{
		// Inside a Swing subclass a bare WIDTH resolves to ImageObserver.WIDTH (1), which collapsed every row.
		OpportunityTable table = new OpportunityTable(null, id -> { }, id -> { });
		Class<?> rowClass = Class.forName(OpportunityTable.class.getName() + "$Row");
		Constructor<?> ctor = rowClass.getDeclaredConstructor(OpportunityTable.class);
		ctor.setAccessible(true);
		JComponent row = (JComponent) ctor.newInstance(table);
		assertEquals(OpportunityTable.WIDTH, row.getMaximumSize().width);
	}

	@Test
	public void unknownNameFallsBackToItemId()
	{
		assertEquals("Item 7", OpportunityTable.favouriteName(7, null));
		assertEquals("Item 7", OpportunityTable.favouriteName(7, ""));
		assertEquals("Foo", OpportunityTable.favouriteName(7, "Foo"));
	}
}
