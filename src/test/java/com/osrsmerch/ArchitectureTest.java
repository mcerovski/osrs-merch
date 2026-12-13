package com.osrsmerch;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.Test;

import static org.junit.Assert.assertTrue;

/**
 * Static checks for Constitution I/III: pure layers stay free of RuneLite types,
 * and no reflection or the word "native" appears in main sources.
 */
public class ArchitectureTest
{
	private static final Path MAIN = Paths.get(System.getProperty("user.dir"), "src", "main", "java");
	private static final Path BASE = MAIN.resolve(Paths.get("com", "osrsmerch"));
	private static final Pattern NATIVE = Pattern.compile("\\bnative\\b");

	@Test
	public void pureLayersDoNotImportRuneLite() throws IOException
	{
		List<String> violations = new ArrayList<>();
		for (String layer : new String[]{"data", "engine", "flips"})
		{
			for (Path file : javaFiles(BASE.resolve(layer)))
			{
				if (read(file).contains("import net.runelite"))
				{
					violations.add(MAIN.relativize(file).toString());
				}
			}
		}
		assertTrue("net.runelite imported in pure layers: " + violations, violations.isEmpty());
	}

	@Test
	public void noReflectionOrNative() throws IOException
	{
		List<String> violations = new ArrayList<>();
		for (Path file : javaFiles(MAIN))
		{
			String content = read(file);
			if (content.contains("java.lang.reflect") || NATIVE.matcher(content).find())
			{
				violations.add(MAIN.relativize(file).toString());
			}
		}
		assertTrue("java.lang.reflect or 'native' used in: " + violations, violations.isEmpty());
	}

	private static List<Path> javaFiles(Path dir) throws IOException
	{
		if (!Files.isDirectory(dir))
		{
			return new ArrayList<>();
		}
		try (Stream<Path> walk = Files.walk(dir))
		{
			return walk.filter(p -> p.toString().endsWith(".java")).collect(Collectors.toList());
		}
	}

	private static String read(Path file) throws IOException
	{
		return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
	}
}
