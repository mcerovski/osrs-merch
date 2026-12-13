package com.osrsmerch.data;

import java.io.IOException;

/** Thrown when the wiki prices API answers with a non-success HTTP status. */
public class PriceApiException extends IOException
{
	private final int status;

	public PriceApiException(int status)
	{
		super("HTTP " + status);
		this.status = status;
	}

	public int getStatus()
	{
		return status;
	}
}
