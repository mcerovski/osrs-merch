package com.osrsmerch;

import com.google.gson.Gson;
import com.osrsmerch.data.WikiPriceClient;
import com.osrsmerch.data.model.HourlyVolumes;
import com.osrsmerch.data.model.ItemMeta;
import com.osrsmerch.data.model.MarketSnapshot;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;

/** Test helper for the captured wiki API fixtures in {@code src/test/resources/fixtures/}. */
public final class Fixtures
{
	/** Top-level timestamp of {@code 1h.json}: the hour bucket the repository requests via ?timestamp=. */
	public static final long HOUR_BUCKET = readBucket();

	private Fixtures()
	{
	}

	public static Reader reader(String name)
	{
		InputStream in = Fixtures.class.getResourceAsStream("/fixtures/" + name);
		if (in == null)
		{
			throw new IllegalArgumentException("Missing fixture: " + name);
		}
		return new InputStreamReader(in, StandardCharsets.UTF_8);
	}

	public static String body(String name)
	{
		try (Reader r = reader(name))
		{
			StringBuilder sb = new StringBuilder();
			char[] buf = new char[8192];
			for (int n; (n = r.read(buf)) != -1; )
			{
				sb.append(buf, 0, n);
			}
			return sb.toString();
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}

	/** A clock instant at which the last complete hour equals {@link #HOUR_BUCKET}. */
	public static Instant nowForBucket()
	{
		return Instant.ofEpochSecond(HOUR_BUCKET + 3600 + 600);
	}

	public static MarketSnapshot fullSnapshot(Instant fetchedAt)
	{
		WikiPriceClient client = client();
		try (Reader mapping = reader("mapping.json");
			Reader latest = reader("latest.json");
			Reader h0 = reader("1h.json");
			Reader h1 = reader("1h-prev1.json");
			Reader h2 = reader("1h-prev2.json");
			Reader h3 = reader("1h-prev3.json"))
		{
			Map<Integer, ItemMeta> items = client.parseMapping(mapping).stream()
				.collect(Collectors.toMap(ItemMeta::getId, Function.identity()));
			List<HourlyVolumes> hours = List.of(client.parseHourly(h0), client.parseHourly(h1),
				client.parseHourly(h2), client.parseHourly(h3));
			return MarketSnapshot.of(items, client.parseLatest(latest), hours, fetchedAt, null, false, false);
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}

	private static WikiPriceClient client()
	{
		return new WikiPriceClient(new OkHttpClient(), new Gson(),
			HttpUrl.get(WikiPriceClient.DEFAULT_BASE_URL + "/"));
	}

	private static long readBucket()
	{
		try (Reader r = reader("1h.json"))
		{
			return client().parseHourly(r).getBucketStart();
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
	}
}
