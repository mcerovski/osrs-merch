package com.osrsmerch.data.model;

import lombok.Value;

/** Static item metadata from the wiki mapping endpoint. */
@Value
public class ItemMeta
{
	int id;
	String name;
	/** Null means no limit. */
	Integer buyLimit;
	boolean members;
}
