package com.osrsmerch.flips;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonWriter;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import lombok.extern.slf4j.Slf4j;

/**
 * Reads and writes {@code <baseDir>/<accountHash>/account.json} (contracts/account-store.md). Atomic writes,
 * corrupt files are renamed aside and treated as missing. Logs never contain paths or account hashes.
 * Blocking I/O: call on the executor only.
 */
@Slf4j
public class FlipStore
{
	static final String FILE = "account.json";
	static final Duration LIMIT_WINDOW = Duration.ofHours(4);
	private static final long UNKNOWN_HASH = -1;

	private final Gson gson;
	private final File baseDir;

	public FlipStore(Gson gson, File baseDir)
	{
		this.gson = gson.newBuilder()
			.registerTypeAdapter(Instant.class, new InstantAdapter().nullSafe())
			.create();
		this.baseDir = baseDir;
	}

	/** Never null. Missing, unreadable, corrupt or newer-version files give an empty store. */
	public AccountStore load(long accountHash, Instant now)
	{
		if (accountHash == UNKNOWN_HASH)
		{
			return AccountStore.empty();
		}
		Path file = file(accountHash);
		if (!Files.exists(file))
		{
			return AccountStore.empty();
		}
		AccountStore store;
		try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8))
		{
			store = gson.fromJson(reader, AccountStore.class);
		}
		catch (JsonParseException e)
		{
			store = null;
		}
		catch (IOException e)
		{
			log.warn("account store unreadable, starting empty");
			return AccountStore.empty();
		}
		if (store == null || store.getSchemaVersion() > AccountStore.SCHEMA_VERSION || !wellFormed(store))
		{
			quarantine(file, now);
			return AccountStore.empty();
		}
		prune(store, now);
		return store;
	}

	/** No-op for the unknown hash. Failures are logged, not thrown. */
	public void save(long accountHash, AccountStore store, Instant now)
	{
		if (accountHash == UNKNOWN_HASH)
		{
			return;
		}
		AccountStore copy = store.copy();
		prune(copy, now);
		Path file = file(accountHash);
		Path tmp = file.resolveSibling(FILE + ".tmp");
		try
		{
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8))
			{
				gson.toJson(copy, writer);
			}
			Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("account store save failed");
			try
			{
				Files.deleteIfExists(tmp);
			}
			catch (IOException ignored)
			{
				// best effort
			}
		}
	}

	private Path file(long accountHash)
	{
		return baseDir.toPath().resolve(Long.toString(accountHash)).resolve(FILE);
	}

	private static boolean wellFormed(AccountStore s)
	{
		return s.getSlots() != null && s.getSlots().size() == AccountStore.SLOT_COUNT
			&& s.getOpenLots() != null && s.getFlips() != null && s.getLimitWindows() != null
			&& s.getFavourites() != null && s.getThresholds() != null;
	}

	private static void prune(AccountStore store, Instant now)
	{
		store.getLimitWindows().removeIf(w -> !w.getStart().plus(LIMIT_WINDOW).isAfter(now));
	}

	private void quarantine(Path file, Instant now)
	{
		log.warn("account store corrupt, starting empty");
		try
		{
			Files.move(file, file.resolveSibling(FILE + ".corrupt-" + now.getEpochSecond()),
				StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e)
		{
			log.warn("account store corrupt file could not be renamed");
		}
	}

	/** Instant as epoch seconds. */
	private static class InstantAdapter extends TypeAdapter<Instant>
	{
		@Override
		public void write(JsonWriter out, Instant value) throws IOException
		{
			out.value(value.getEpochSecond());
		}

		@Override
		public Instant read(JsonReader in) throws IOException
		{
			return Instant.ofEpochSecond(in.nextLong());
		}
	}
}
