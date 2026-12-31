package com.hmbre.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * What a name says, by the everyday words in it. No name of any mod is known here: a method is one
 * that ends a body when it says so in plain English, whatever else its name consists of.
 */
public final class Verbs {

    private static final Set<String> END = Set.of("kill", "erase", "remove", "delete", "discard",
            "destroy", "purge", "annihilate", "obliterate", "unregister");
    private static final Set<String> ENDED = Set.of("killed", "erased", "removed", "deleted", "discarded",
            "destroyed", "dead");
    /** What may follow the verb when the body itself is meant, not something of it. */
    private static final Set<String> BODY = Set.of("entity", "mob", "boss", "body", "living", "self",
            "it", "from", "no", "without", "now", "server", "client", "level", "world");
    private static final Set<String> TELL = Set.of("sync", "resync", "synchronize", "synchronise", "broadcast");
    /** Beginnings of names that ask or tell of it instead of doing it. */
    private static final Set<String> TELLS = Set.of("on", "is", "has", "can", "should", "get", "was",
            "did", "will", "handle", "pre", "post", "before", "after", "may", "count", "allow", "un",
            "undo", "not", "no", "never", "deny", "block", "prevent", "cancel", "stop");

    /** What calls a boss, and what sends it away again, as a word in a command. */
    private static final Set<String> CALLS = Set.of("summon", "spawn", "start", "begin", "call", "invoke");

    private Verbs() {}

    public static boolean calls(String word) {
        return CALLS.contains(word.toLowerCase(Locale.ROOT));
    }

    static List<String> words(String name) {
        List<String> out = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean letter = Character.isLetter(ch);
            boolean begins = letter && Character.isUpperCase(ch) && i > 0
                    && (!Character.isUpperCase(name.charAt(i - 1))
                    || i + 1 < name.length() && Character.isLowerCase(name.charAt(i + 1)));
            if ((begins || !letter) && word.length() > 0) {
                out.add(word.toString().toLowerCase(Locale.ROOT));
                word.setLength(0);
            }
            if (letter) {
                word.append(ch);
            }
        }
        if (word.length() > 0) {
            out.add(word.toString().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    /** A method of this name puts an end to the body it is given. */
    public static boolean endsBody(String name) {
        List<String> words = words(name);
        if (words.isEmpty() || TELLS.contains(words.get(0))) {
            return false;
        }
        for (int i = 0; i < words.size(); i++) {
            if (END.contains(words.get(i))) {
                return i + 1 == words.size() || BODY.contains(words.get(i + 1));
            }
        }
        return false;
    }

    /** A method of this name writes where a body is. */
    public static boolean setsPosition(String name) {
        List<String> words = words(name);
        int at = words.indexOf("set");
        return at >= 0 && at + 1 < words.size()
                && (words.get(at + 1).equals("pos") || words.get(at + 1).equals("position"));
    }

    /** A method of this name only tells the clients what is so. */
    public static boolean tellsClients(String name) {
        List<String> words = words(name);
        return !words.isEmpty() && TELL.contains(words.get(0));
    }

    /** A flag of this name says that it is over. */
    public static boolean ended(String name) {
        List<String> words = words(name);
        return !words.isEmpty() && ENDED.contains(words.get(words.size() - 1))
                && (words.size() == 1 || words.size() == 2 && words.get(0).equals("is"));
    }
}
