package com.modcritic.invmgr.engine;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what the speech recognizer heard into a new box: a name, three measurements, and
 * optionally an ID. This is the text half of Voice Command; the recording happens elsewhere.
 *
 * <p>The rule is short. <b>The last three numbers said are the width, the length and the
 * height, in that order, and the words before them are the name.</b> So "kitchen set, cookie
 * cutters, trays, width 15, length 17, height 13" and "kitchen set cookie cutters trays 15 17 13"
 * both give a box called "kitchen set, cookie cutters, trays", 15 by 17 by 13. A number earlier
 * in the sentence belongs to the name: "two by four lumber, 96, 4, 2" is named "two by four
 * lumber". The word "width" (or "with", which is what recognizers often hear) at the end of the
 * name is dropped, and so are words like "length" between the numbers. Words said after the three
 * numbers are added to the end of the name, so nothing said is lost: "toolbox 15 17 13 blue" is
 * named "toolbox, blue".
 *
 * <p><b>"ID" starts the ID.</b> Once a name and three numbers have been said, "ID" followed by
 * more words puts those words in the box's ID field: "... 13 ID garage shelf two". An "ID"
 * before that point is part of the name. Recognizers write "ID" several ways, and all of them
 * count: "ID", "I.D.", "I d", "I'd", and "I did" or "I didn't", which is how Moonshine heard
 * "ID box" said quickly on a phone in 2026-11.
 *
 * <p><b>"End" ends the sentence early.</b> Said as a word of its own before three numbers, it
 * means there are no measurements to come: everything before it is the name ({@link #ended}). A
 * word that only contains it, such as "bookends", does not count, and once three numbers have been
 * said "end" is just a word.
 *
 * <p><b>Numbers arrive as digits or as words, and recognizers mix both.</b> Everything here
 * reads "15", "fifteen", "twenty-two", "a hundred and five", "one oh five", "fifteen and a half",
 * "14.375", "fourteen point three seven five", "fifty six point fifty five" and "fourteen points
 * three hundred seventy five". Halves, quarters and eighths join the number before them: "and a
 * half", "and a quarter", "and three quarters", "and an eighth" and "and five eighths". Each number is taken in whatever unit the app is showing;
 * converting is the dialog's job.
 *
 * <p><b>A pause ends a number.</b> The recognizer marks a pause with a period, or by starting a new
 * line (each line is a stretch of speech between pauses), so "Fifty." then "Three point five five"
 * is 50 and 3.55, where "fifty three point five five" said straight through is 53.55. The one
 * exception is "point": "Fifty five." then "Point seventeen." is 55.17, because "point" can only
 * go on with the number before it. Commas are not pauses here; recognizers put them inside numbers
 * too ("Fourteen points, three, seven, five").
 *
 * <p><b>Hesitations are not words.</b> "Um", "uh", "ah", "hmm", "mm-hmm" and their stretched
 * spellings are taken out before anything else is read, and an ellipsis is a pause like a period,
 * so neither ends up in a box. What punctuation they leave behind is cleaned up with the rest.
 *
 * <p><b>A last word "and" may have been "end".</b> Recognizers write one for the other, so when
 * "and" is the last word heard, on its own and before three numbers, {@link #endedOnAnd} gives the
 * name before it, the way {@link #ended} does for "end". Whether a pause after it was long enough
 * to mean it is for the listening code to decide. Either way an "and" just before the cut is left
 * out of the name too, so "Coats, and, end", an "end" said twice, is named "Coats".
 *
 * <p><b>"Preset" and a preset's name stand for its three sizes.</b> "Books, preset Lg, ID box" is
 * named "Books" and has the Lg preset's width, length and height, as if they had been said. The
 * name can be said as letters, apart or together ("L G", "L. G.", "Lg"), or as one of the preset's
 * voice keywords, word for word ("preset large", "preset file box"); the longest that fits wins.
 * After that the words count as three numbers for every other rule here, so "ID" counts after
 * them, and "end" does not.
 *
 * <p>Nothing is guessed. A sentence without a name and three numbers reads as nothing yet, which
 * is also how the recording knows it can stop listening soon.
 */
public final class VoiceCommand {

    /**
     * What a sentence said.
     *
     * @param name the words before the measurements, with their capitals, and with a period the
     *        recognizer put between them turned into a comma
     * @param width the first of the last three numbers
     * @param length the second
     * @param height the third
     * @param id the words after "ID", or empty when none followed it
     * @param idSaid whether "ID" was said after the measurements, even with nothing after it yet
     */
    public record Reading(String name, double width, double length, double height, String id,
            boolean idSaid) {
    }

    /**
     * A preset as Voice Command can hear it: its name, its voice keywords, and its sizes in the
     * units the app is showing, since every spoken number is taken in those.
     */
    public record Shortcut(String name, List<String> keywords, double width, double length, double height) {
    }

    /** A preset heard at some point in the sentence, and the index of the token after its name. */
    private record PresetSaid(Shortcut preset, int end) {
    }

    /**
     * A word or a number as it appears in what was heard: its text, where it sits, and whether the
     * recognizer marked a pause just before it.
     */
    private record Token(String text, int start, int end, boolean afterPause) {

        boolean isDigits() {
            return Character.isDigit(text.charAt(0));
        }
    }

    /** A number found in the sentence, and the tokens it took up, from {@code first} to before {@code end}. */
    private record Spoken(double value, int first, int end) {
    }

    /** A whole number read from the tokens, and the index of the token after it. */
    private record Whole(long value, int end) {
    }

    /** The digits of a decimal part, and the index of the token after them. */
    private record Fraction(String digits, int end) {
    }

    /**
     * The most digits a number may have. A box has no use for more, and a longer run of digits
     * is a recognizer's mistake that would otherwise overflow.
     */
    private static final int MAX_DIGITS = 9;

    /**
     * Digits (with a decimal part, or with commas between thousands) or a run of letters, with
     * straight or curly apostrophes. A hyphen, a period or a comma ends a word, which splits
     * "twenty-two" and "I.D." into their parts and leaves the punctuation out.
     */
    private static final Pattern TOKEN =
            Pattern.compile("\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?|\\d+(?:\\.\\d+)?|[\\p{L}'\u2019]+");

    private static final Map<String, Integer> UNITS = Map.of(
            "zero", 0, "one", 1, "two", 2, "three", 3, "four", 4,
            "five", 5, "six", 6, "seven", 7, "eight", 8, "nine", 9);

    private static final Map<String, Integer> TEENS = Map.of(
            "ten", 10, "eleven", 11, "twelve", 12, "thirteen", 13, "fourteen", 14,
            "fifteen", 15, "sixteen", 16, "seventeen", 17, "eighteen", 18, "nineteen", 19);

    private static final Map<String, Integer> TENS = Map.of(
            "twenty", 20, "thirty", 30, "forty", 40, "fifty", 50,
            "sixty", 60, "seventy", 70, "eighty", 80, "ninety", 90);

    /**
     * What marks a pause between two words: a period or a mark that ends a sentence, an ellipsis
     * written as one character, or a line break, which is where one of the recognizer's lines
     * ends and the next begins. An ellipsis written as three periods is a period already.
     */
    private static final Pattern PAUSE = Pattern.compile("[.!?;:\u2026\\n]");

    /**
     * Hesitation sounds a recognizer writes down: "um", "uh", "uhm", "ah", "hmm", "mhm",
     * "mm-hmm", "uh-huh", and their stretched spellings ("umm", "hmmm"). Only a whole word
     * matches, so "Umbrella" and "Uhaul" keep their letters, and a lone "M" stays.
     */
    private static final Pattern FILLER = Pattern.compile(
            "(?i)(?<![\\p{L}'-])(?:u+h+-h+u+h+|m+-h+m+|u+m+|u+h+m*|a+h+|h+m+|m{2,}|m+h+m+)(?![\\p{L}'-])");

    /** The words that start a decimal part. "points" is how recognizers often hear "point". */
    private static final Set<String> POINT = Set.of("point", "points", "dot");

    /**
     * Words a speaker puts just before the first measurement, dropped from the end of the name.
     * "with" is there because recognizers hear "width" as "with" more often than not.
     */
    private static final Set<String> MEASUREMENT_WORDS = Set.of(
            "width", "with", "wide", "length", "long", "height", "high", "tall", "depth", "deep",
            "by", "x", "times", "and", "inch", "inches", "centimeter", "centimeters", "cm");

    /**
     * Eighths said after "and": how many eighths each way of saying the count gives, for "and three
     * eighths" or "and 3 eighths". "an" and "a" are one, for "and an eighth".
     */
    private static final Map<String, Integer> EIGHTHS = Map.of(
            "a", 1, "an", 1, "one", 1, "two", 2, "three", 3, "four", 4, "five", 5, "six", 6,
            "seven", 7);

    private VoiceCommand() {
    }

    /** {@link #read(String, List)} with no presets. */
    public static Optional<Reading> read(String heard) {
        return read(heard, List.of());
    }

    /**
     * Reads a sentence, or returns nothing while it does not yet have a name and three numbers.
     *
     * @param heard the recognizer's text so far; {@code null} reads as nothing
     * @param presets the room's presets, which "preset" and a name can stand for
     */
    public static Optional<Reading> read(String heard, List<Shortcut> presets) {
        if (heard == null) {
            return Optional.empty();
        }
        String said = withoutFillers(heard);
        List<Token> tokens = tokens(said);
        List<Spoken> numbers = numbers(tokens, presets);

        int idAt = idKeyword(tokens, numbers);
        int measuredEnd = idAt < 0 ? tokens.size() : idAt;
        List<Spoken> measured = numbers.stream().filter(n -> n.end() <= measuredEnd).toList();
        if (measured.size() < 3) {
            return Optional.empty();
        }
        List<Spoken> lastThree = measured.subList(measured.size() - 3, measured.size());

        int nameStart = 0;
        int nameEnd = lastThree.get(0).first();
        if (nameEnd >= 2 && word(tokens, 0, "add") && word(tokens, 1, "item")) {
            nameStart = 2;
        }
        while (nameEnd > nameStart && MEASUREMENT_WORDS.contains(tokens.get(nameEnd - 1).text())) {
            nameEnd--;
        }
        if (nameEnd <= nameStart) {
            return Optional.empty();
        }
        String name = tidy(said.substring(tokens.get(nameStart).start(), tokens.get(nameEnd - 1).end()));
        String after = wordsAfter(said, tokens, lastThree.get(2).end(), idAt < 0 ? tokens.size() : idAt);
        if (!after.isEmpty()) {
            name = name + ", " + after;
        }

        String id = "";
        if (idAt >= 0) {
            int afterId = idAt + idWords(tokens, idAt);
            if (afterId < tokens.size()) {
                id = tidy(said.substring(tokens.get(afterId).start()));
            }
        }
        return Optional.of(new Reading(name, lastThree.get(0).value(), lastThree.get(1).value(),
                lastThree.get(2).value(), id, idAt >= 0));
    }

    /**
     * The name, when "end" was said as a word of its own before three numbers: everything said
     * before it, tidied the way a name is, and possibly empty. Nothing when "end" was not said, or
     * only came after three numbers, where it is just a word of the name.
     */
    public static Optional<String> ended(String heard) {
        return ended(heard, List.of());
    }

    /** {@link #ended(String)}, with a preset said counting as its three numbers. */
    public static Optional<String> ended(String heard, List<Shortcut> presets) {
        if (heard == null) {
            return Optional.empty();
        }
        String said = withoutFillers(heard);
        List<Token> tokens = tokens(said);
        List<Spoken> numbers = numbers(tokens, presets);
        for (int at = 0; at < tokens.size(); at++) {
            int before = at;
            if (!word(tokens, at, "end") || numbers.stream().filter(n -> n.end() <= before).count() >= 3) {
                continue;
            }
            return Optional.of(nameBefore(said, tokens, at));
        }
        return Optional.empty();
    }

    /**
     * The name, when the last word heard is "and" as a word of its own and fewer than three numbers
     * came before it: everything said before it, tidied the way a name is, and possibly empty.
     * Nothing when the last word is anything else ("bookstand" is not "and"), or once three numbers
     * have been said. A recognizer can write "end" as "and", and nobody ends a name on "and".
     */
    public static Optional<String> endedOnAnd(String heard, List<Shortcut> presets) {
        if (heard == null) {
            return Optional.empty();
        }
        String said = withoutFillers(heard);
        List<Token> tokens = tokens(said);
        int last = tokens.size() - 1;
        if (!word(tokens, last, "and") || numbers(tokens, presets).stream().filter(n -> n.end() <= last).count() >= 3) {
            return Optional.empty();
        }
        return Optional.of(nameBefore(said, tokens, last));
    }

    /**
     * The words before token {@code at}, tidied the way a name is, leaving out any "and" just
     * before it: an "end" the recognizer first wrote as "and" and then heard again, "and, end", is
     * the end said twice, and neither word belongs in the name. Possibly empty.
     */
    private static String nameBefore(String said, List<Token> tokens, int at) {
        int cut = at;
        while (cut > 0 && word(tokens, cut - 1, "and")) {
            cut--;
        }
        return cut == 0 ? "" : tidy(said.substring(0, tokens.get(cut - 1).end()));
    }

    /**
     * Everything heard, tidied the way a name is: the recognizer's pauses become commas and it all
     * sits on one line. For a sentence that ended without a reading, whose words go into the Name box.
     */
    public static String asName(String heard) {
        return heard == null ? "" : tidy(withoutFillers(heard));
    }

    /** The sentence without its hesitation sounds, and without the double spaces they leave. */
    private static String withoutFillers(String heard) {
        return FILLER.matcher(heard).replaceAll("").replaceAll("[ \\t]{2,}", " ");
    }

    /**
     * The words from token {@code from} to before token {@code to}, tidied, without the measurement
     * words that start them ("13 inches"): what was said between the last number and "ID", or the end.
     */
    private static String wordsAfter(String heard, List<Token> tokens, int from, int to) {
        while (from < to && MEASUREMENT_WORDS.contains(tokens.get(from).text())) {
            from++;
        }
        return from < to ? tidy(heard.substring(tokens.get(from).start(), tokens.get(to - 1).end())) : "";
    }

    /** Every number in a sentence, in order. For tests, and for anyone checking what was heard. */
    static List<Double> numbersIn(String heard) {
        return numbers(tokens(withoutFillers(heard)), List.of()).stream().map(Spoken::value).toList();
    }

    private static List<Token> tokens(String heard) {
        List<Token> tokens = new ArrayList<>();
        Matcher m = TOKEN.matcher(heard);
        int previousEnd = 0;
        while (m.find()) {
            boolean afterPause = !tokens.isEmpty() && PAUSE.matcher(heard.substring(previousEnd, m.start())).find();
            tokens.add(new Token(m.group().replace(",", "").replace('\u2019', '\'').toLowerCase(Locale.ROOT),
                    m.start(), m.end(), afterPause));
            previousEnd = m.end();
        }
        return tokens;
    }

    private static boolean word(List<Token> tokens, int at, String text) {
        return at >= 0 && at < tokens.size() && tokens.get(at).text().equals(text);
    }

    /**
     * Where "ID" starts, or -1. It counts only once three numbers have been said, so an "ID" in
     * the name is just a word.
     */
    private static int idKeyword(List<Token> tokens, List<Spoken> numbers) {
        for (int at = 0; at < tokens.size(); at++) {
            if (idWords(tokens, at) == 0) {
                continue;
            }
            int before = at;
            if (numbers.stream().filter(n -> n.end() <= before).count() >= 3) {
                return at;
            }
        }
        return -1;
    }

    /**
     * How many tokens the word "ID" takes up at {@code at}, or 0 when it does not start there.
     * "ID", "Id" and "I'd" are one token; "I.D.", "I-D" and "I d" arrive as "i" and "d"; and
     * recognizers also hear it as "I did" and "I didn't".
     */
    private static int idWords(List<Token> tokens, int at) {
        if (word(tokens, at, "id") || word(tokens, at, "i'd")) {
            return 1;
        }
        if (word(tokens, at, "i") && (word(tokens, at + 1, "d") || word(tokens, at + 1, "did")
                || word(tokens, at + 1, "didn't"))) {
            return 2;
        }
        return 0;
    }

    /**
     * The numbers in the sentence, in order, with a preset said standing for three: its width,
     * length and height, all taking up the words from "preset" to the end of its name.
     */
    private static List<Spoken> numbers(List<Token> tokens, List<Shortcut> presets) {
        List<Spoken> found = new ArrayList<>();
        int at = 0;
        while (at < tokens.size()) {
            PresetSaid preset = preset(tokens, at, presets);
            if (preset != null) {
                found.add(new Spoken(preset.preset().width(), at, preset.end()));
                found.add(new Spoken(preset.preset().length(), at, preset.end()));
                found.add(new Spoken(preset.preset().height(), at, preset.end()));
                at = preset.end();
                continue;
            }
            Spoken number = number(tokens, at);
            if (number == null) {
                at++;
            } else {
                found.add(number);
                at = number.end();
            }
        }
        return found;
    }

    /**
     * The preset said starting at {@code at}: "preset" (or "presets", or "pre set") and then a
     * preset's name or keyword, the one taking the most words when several fit. Null otherwise,
     * including "preset" followed by no preset's name, which leaves it an ordinary word.
     */
    private static PresetSaid preset(List<Token> tokens, int at, List<Shortcut> presets) {
        int after;
        if (word(tokens, at, "preset") || word(tokens, at, "presets")) {
            after = at + 1;
        } else if (word(tokens, at, "pre") && word(tokens, at + 1, "set")) {
            after = at + 2;
        } else {
            return null;
        }
        PresetSaid best = null;
        for (Shortcut preset : presets) {
            int took = wordsNaming(tokens, after, preset);
            if (took > 0 && (best == null || after + took > best.end())) {
                best = new PresetSaid(preset, after + took);
            }
        }
        return best;
    }

    /**
     * How many words from {@code at} name the preset, or 0: one of its keywords word for word, or
     * its name's letters and digits, said in one word or spread over several ("l", "g" for "Lg").
     */
    private static int wordsNaming(List<Token> tokens, int at, Shortcut preset) {
        int most = 0;
        for (String keyword : preset.keywords()) {
            List<Token> words = tokens(keyword);
            boolean fits = !words.isEmpty() && at + words.size() <= tokens.size();
            for (int i = 0; fits && i < words.size(); i++) {
                fits = tokens.get(at + i).text().equals(words.get(i).text());
            }
            if (fits) {
                most = Math.max(most, words.size());
            }
        }
        String letters = preset.name().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
        StringBuilder joined = new StringBuilder();
        for (int i = at; !letters.isEmpty() && i < tokens.size() && joined.length() < letters.length(); i++) {
            joined.append(tokens.get(i).text());
            if (joined.toString().equals(letters)) {
                most = Math.max(most, i - at + 1);
            }
        }
        return most;
    }

    /**
     * The number starting at {@code at}, with any decimal part and any half, quarter or eighths said
     * after "and", or {@code null}.
     */
    private static Spoken number(List<Token> tokens, int at) {
        String text = tokens.get(at).text();
        if (tokens.get(at).isDigits() && text.contains(".")) {
            return new Spoken(Double.parseDouble(text), at, at + 1);
        }
        Whole whole = whole(tokens, at);
        if (whole == null) {
            return null;
        }
        double value = whole.value();
        int end = whole.end();
        if (end < tokens.size() && POINT.contains(tokens.get(end).text())) {
            Fraction fraction = fraction(tokens, end + 1);
            if (fraction != null) {
                value = Double.parseDouble(whole.value() + "." + fraction.digits());
                end = fraction.end();
            }
        }
        if (word(tokens, end, "and") && end + 2 < tokens.size()) {
            String count = tokens.get(end + 1).text();
            String part = tokens.get(end + 2).text();
            boolean one = count.equals("a") || count.equals("one");
            if (one && part.equals("half")) {
                value += 0.5;
                end += 3;
            } else if (one && part.equals("quarter")) {
                value += 0.25;
                end += 3;
            } else if (count.equals("three") && (part.equals("quarters") || part.equals("quarter"))) {
                value += 0.75;
                end += 3;
            } else if (eighths(count, part) > 0) {
                value += eighths(count, part) / 8.0;
                end += 3;
            }
        }
        return new Spoken(value, at, end);
    }

    /**
     * How many eighths "count part" says, such as "three eighths", "3 eighths" or "an eighth", or 0
     * when it says none. One eighth takes "eighth"; more take "eighths", though a recognizer that
     * drops the s is forgiven.
     */
    private static int eighths(String count, String part) {
        if (!part.equals("eighths") && !part.equals("eighth")) {
            return 0;
        }
        Integer n = EIGHTHS.get(count);
        if (n == null && count.matches("[1-7]")) {
            n = Integer.parseInt(count);
        }
        return n == null ? 0 : n;
    }

    /**
     * A whole number starting at {@code at}: its value and the index after it, or {@code null}.
     *
     * <p>Each word has to be able to follow the one before it, which is what splits a run of
     * numbers said without pauses: in "twenty two fourteen", "fourteen" cannot follow "two", so
     * it starts the next number.
     */
    private static Whole whole(List<Token> tokens, int at) {
        Token first = tokens.get(at);
        if (first.isDigits()) {
            return first.text().length() > MAX_DIGITS
                    ? null : new Whole(Long.parseLong(first.text()), at + 1);
        }
        boolean digitByDigit = UNITS.containsKey(first.text())
                && (word(tokens, at + 1, "oh") || word(tokens, at + 1, "zero"))
                && at + 2 < tokens.size() && UNITS.containsKey(tokens.get(at + 2).text())
                && !tokens.get(at + 1).afterPause() && !tokens.get(at + 2).afterPause();
        if (digitByDigit) {
            // "one oh five": a number read out digit by digit.
            Fraction digits = digitWords(tokens, at);
            return digits.digits().length() > MAX_DIGITS
                    ? null : new Whole(Long.parseLong(digits.digits()), digits.end());
        }

        long total = 0;
        long current = 0;
        String last = null;
        int end = at;
        while (end < tokens.size()) {
            if (end > at && tokens.get(end).afterPause()) {
                break;
            }
            String w = tokens.get(end).text();
            String kind = kind(w);
            boolean afterScale = last == null || last.equals("hundred") || last.equals("thousand")
                    || last.equals("and");
            boolean scaleNext = word(tokens, end + 1, "hundred") || word(tokens, end + 1, "thousand");
            if (w.equals("a") && end == at && scaleNext) {
                // "a hundred" is one hundred.
                current = 1;
                kind = "unit";
            } else if (kind == null) {
                // "one hundred and five": an "and" counts only between a hundred or thousand and
                // the rest of the number.
                String next = end + 1 < tokens.size() && !tokens.get(end + 1).afterPause()
                        ? kind(tokens.get(end + 1).text()) : null;
                boolean joins = ("hundred".equals(last) || "thousand".equals(last))
                        && ("unit".equals(next) || "teen".equals(next) || "tens".equals(next));
                if (w.equals("and") && joins) {
                    last = "and";
                    end++;
                    continue;
                }
                break;
            } else if (kind.equals("unit") && (afterScale || last.equals("tens"))
                    && !(w.equals("zero") && last != null)) {
                current += UNITS.get(w);
            } else if ((kind.equals("teen") || kind.equals("tens")) && afterScale) {
                current += kind.equals("teen") ? TEENS.get(w) : TENS.get(w);
            } else if (kind.equals("hundred") && ("unit".equals(last) || "teen".equals(last))
                    && current > 0 && current < 100) {
                current *= 100;
            } else if (kind.equals("thousand") && last != null && !last.equals("and") && current > 0) {
                total += current * 1000;
                current = 0;
            } else {
                break;
            }
            last = kind;
            end++;
        }
        if (end == at || "and".equals(last)) {
            return null;
        }
        return new Whole(total + current, end);
    }

    private static String kind(String w) {
        if (UNITS.containsKey(w)) {
            return "unit";
        }
        if (TEENS.containsKey(w)) {
            return "teen";
        }
        if (TENS.containsKey(w)) {
            return "tens";
        }
        if (w.equals("hundred") || w.equals("thousand")) {
            return w;
        }
        return null;
    }

    /**
     * The digits after "point", starting at {@code at}: the digit string and the index after it,
     * or {@code null}. Read three ways: digits ("point 375"), one spoken number ("point fifty
     * five", "point three hundred seventy five"), or one digit per word ("point three seven five").
     */
    private static Fraction fraction(List<Token> tokens, int at) {
        if (at >= tokens.size()) {
            return null;
        }
        Token first = tokens.get(at);
        if (first.isDigits() && !first.text().contains(".")) {
            return first.text().length() > MAX_DIGITS ? null : new Fraction(first.text(), at + 1);
        }
        String kind = kind(first.text());
        boolean oneNumber = "teen".equals(kind) || "tens".equals(kind)
                || ("unit".equals(kind) && word(tokens, at + 1, "hundred"));
        if (oneNumber) {
            Whole spoken = whole(tokens, at);
            return spoken == null ? null : new Fraction(String.valueOf(spoken.value()), spoken.end());
        }
        Fraction digits = digitWords(tokens, at);
        return digits.digits().isEmpty() || digits.digits().length() > MAX_DIGITS ? null : digits;
    }

    /** Digits said one word each ("three seven five", "one oh five"), from {@code at} to a pause. */
    private static Fraction digitWords(List<Token> tokens, int at) {
        StringBuilder digits = new StringBuilder();
        int end = at;
        while (end < tokens.size() && (end == at || !tokens.get(end).afterPause())
                && (UNITS.containsKey(tokens.get(end).text()) || word(tokens, end, "oh"))) {
            digits.append(UNITS.getOrDefault(tokens.get(end).text(), 0));
            end++;
        }
        return new Fraction(digits.toString(), end);
    }

    /**
     * Cleans a stretch of what was heard into a field's text. A recognizer marks a pause with a
     * period ("Kitchen set. Cookie cutters. Trays"), an ellipsis or a new line, which in a name is
     * a comma; a run of marks, like the "..," a removed "um" can leave, is one comma, and marks at
     * either end are dropped. A period with no space after it stays, as in "2.5" or "I.D".
     */
    private static String tidy(String text) {
        String commas = text.replaceAll("\\s*[.;:!?\u2026]+\\s+", ", ").replaceAll("\\s*\\n\\s*", ", ")
                .replaceAll("(,\\s*)+", ", ");
        return commas.replaceAll("^[\\s.,;:!?\u2026]+|[\\s.,;:!?\u2026]+$", "");
    }
}
