package se.cloudneutral.betting.core.util;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.util.Pair;

public class RandomData {
    private static final Logger logger = LoggerFactory.getLogger(RandomData.class);

    private static final List<String> firstNames = new ArrayList<>();

    private static final List<String> surNames = new ArrayList<>();

    static {
        firstNames.addAll(readLines("random/firstnames.txt"));
        surNames.addAll(readLines(("random/surnames.txt")));
    }

    private static List<String> readLines(String path) {
        try (InputStream resource = new ClassPathResource(path).getInputStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(resource))) {
            return reader.lines().collect(Collectors.toList());
        } catch (IOException e) {
            logger.error("", e);
        }
        return Collections.emptyList();
    }

    public static <E> E selectRandom(List<E> collection) {
        if (collection.isEmpty()) {
            throw new IllegalArgumentException("Empty collection");
        }
        return collection.get(ThreadLocalRandom.current().nextInt(collection.size()));
    }

    public static Pair<String, String> randomFullNameAndEmail(String domain) {
        String firstName = randomFirstName();
        String lastName = randomLastName();
        // Name parts can contain spaces and apostrophes ("De La Cruz", "O'Brien"); keep letters only
        String localPart = firstName.replaceAll("[^A-Za-z]", "") + "." + lastName.replaceAll("[^A-Za-z]", "");
        return Pair.of(firstName + " " + lastName, (localPart + "@" + domain).toLowerCase());
    }

    public static String randomFirstName() {
        return selectRandom(firstNames);
    }

    public static String randomLastName() {
        return selectRandom(surNames);
    }

    /**
     * Sun Tzu, The Art of War, in Lionel Giles' 1910 translation.
     */
    public static final List<String> QUOTES = Arrays.asList(
            "All warfare is based on deception. - Sun Tzu",
            "If you know the enemy and know yourself, you need not fear the result of a hundred battles. - Sun Tzu",
            "Supreme excellence consists in breaking the enemy's resistance without fighting. - Sun Tzu",
            "The general who wins a battle makes many calculations in his temple ere the battle is fought. - Sun Tzu",
            "The victorious strategist only seeks battle after the victory has been won, whereas he who is destined "
            + "to defeat first fights and afterwards looks for victory. - Sun Tzu",
            "To secure ourselves against defeat lies in our own hands, but the opportunity of defeating the enemy is "
            + "provided by the enemy himself. - Sun Tzu",
            "One may know how to conquer without being able to do it. - Sun Tzu",
            "In war, then, let your great object be victory, not lengthy campaigns. - Sun Tzu",
            "There is no instance of a country having benefited from prolonged warfare. - Sun Tzu",
            "Let your plans be dark and impenetrable as night, and when you move, fall like a thunderbolt. - Sun Tzu",
            "Appear at points which the enemy must hasten to defend; march swiftly to places where you are not "
            + "expected. - Sun Tzu",
            "If your opponent is of choleric temper, seek to irritate him. - Sun Tzu"
    );

    public static String randomQuote() {
        return selectRandom(QUOTES);
    }
}
