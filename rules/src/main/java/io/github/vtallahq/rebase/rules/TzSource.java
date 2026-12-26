package io.github.vtallahq.rebase.rules;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.Month;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.time.zone.ZoneOffsetTransition;
import java.time.zone.ZoneOffsetTransitionRule;
import java.time.zone.ZoneOffsetTransitionRule.TimeDefinition;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Parses tz source text (see zic(8)) and compiles each zone to {@link ZoneRules}. The walk through
 * a zone's eras follows the order of events documented for zic. Anything this class does not
 * understand is an error, because a silently wrong offset would move money.
 */
final class TzSource {
  private static final int DAY = 86_400;

  /** A day such as "8", "lastSun", "Sun>=8" or "Sat<=30". */
  private record Day(int dayOfMonth, DayOfWeek weekday, boolean before) {
    static final Day FIRST = new Day(1, null, false);

    static Day parse(String text) {
      if (text.startsWith("last")) {
        return new Day(-1, parseWeekday(text.substring(4)), true);
      }
      int comparison = Math.max(text.indexOf(">="), text.indexOf("<="));
      if (comparison < 0) {
        return new Day(Integer.parseInt(text), null, false);
      }
      return new Day(
          Integer.parseInt(text.substring(comparison + 2)),
          parseWeekday(text.substring(0, comparison)),
          text.charAt(comparison) == '<');
    }

    LocalDate in(int year, Month month) {
      LocalDate first = LocalDate.of(year, month, 1);
      LocalDate date =
          dayOfMonth < 0
              ? first.with(TemporalAdjusters.lastDayOfMonth())
              : first.withDayOfMonth(dayOfMonth);
      if (weekday == null) {
        return date;
      }
      return date.with(
          before
              ? TemporalAdjusters.previousOrSame(weekday)
              : TemporalAdjusters.nextOrSame(weekday));
    }
  }

  /** A clock reading plus which clock it is on. Seconds may exceed a day (24:00, 25:00). */
  private record Clock(int seconds, TimeDefinition basis) {
    static final Clock MIDNIGHT = new Clock(0, TimeDefinition.WALL);

    static Clock parse(String text) {
      return switch (text.charAt(text.length() - 1)) {
        case 'u', 'g', 'z' -> new Clock(duration(trimLast(text)), TimeDefinition.UTC);
        case 's' -> new Clock(duration(trimLast(text)), TimeDefinition.STANDARD);
        case 'w' -> new Clock(duration(trimLast(text)), TimeDefinition.WALL);
        default -> new Clock(duration(text), TimeDefinition.WALL);
      };
    }

    long toEpoch(LocalDate date, int standard, int save) {
      long utc = date.toEpochDay() * DAY + seconds;
      return switch (basis) {
        case UTC -> utc;
        case STANDARD -> utc - standard;
        case WALL -> utc - standard - save;
      };
    }
  }

  private record Rule(int from, int to, Month month, Day day, Clock at, int save) {
    boolean perpetual() {
      return to == Integer.MAX_VALUE;
    }

    /** Last year in which this rule still differs from "repeats every year". */
    int settledYear() {
      return perpetual() ? from : to;
    }

    long epochIn(int year, int standard, int currentSave) {
      return at.toEpoch(day.in(year, month), standard, currentSave);
    }

    ZoneOffsetTransitionRule toJava(int standard, int saveBefore) {
      int dayOfMonth = day.dayOfMonth;
      DayOfWeek weekday = day.weekday;
      if (day.before && dayOfMonth > 0) {
        // Java has no "on or before"; Sat<=30 is the same day as Sat>=24.
        dayOfMonth -= 6;
      }
      int extraDays = at.seconds == DAY ? 0 : Math.floorDiv(at.seconds, DAY);
      if (extraDays != 0) {
        dayOfMonth += extraDays;
        weekday = weekday == null ? null : weekday.plus(extraDays);
      }
      if (day.dayOfMonth < 0 ? extraDays != 0 : dayOfMonth < 1 || dayOfMonth > 28) {
        throw new IllegalArgumentException("Cannot express perpetual rule in java.time: " + this);
      }
      int seconds = at.seconds - extraDays * DAY;
      boolean endOfDay = seconds == DAY;
      return ZoneOffsetTransitionRule.of(
          month,
          dayOfMonth,
          weekday,
          endOfDay ? LocalTime.MIDNIGHT : LocalTime.ofSecondOfDay(seconds),
          endOfDay,
          at.basis,
          ZoneOffset.ofTotalSeconds(standard),
          ZoneOffset.ofTotalSeconds(standard + saveBefore),
          ZoneOffset.ofTotalSeconds(standard + save));
    }
  }

  /** One zone line: an offset, fixed or named daylight rules, and when the line stops applying. */
  private record Era(
      int standard, String ruleName, int fixedSave, LocalDate untilDate, Clock untilTime) {
    boolean last() {
      return untilDate == null;
    }

    long until(int save) {
      return last() ? Long.MAX_VALUE : untilTime.toEpoch(untilDate, standard, save);
    }
  }

  private final Map<String, List<Rule>> rules = new HashMap<>();
  private final Map<String, List<Era>> zones = new TreeMap<>();
  private final Map<String, String> links = new TreeMap<>();
  private List<Era> openZone;

  void parse(String text) {
    for (String raw : text.split("\n")) {
      String line = raw.replaceFirst("#.*", "").strip();
      if (line.isEmpty()) {
        continue;
      }
      try {
        parseLine(line.split("\\s+"));
      } catch (RuntimeException e) {
        throw new IllegalArgumentException("Cannot read tz source line: " + raw.strip(), e);
      }
    }
  }

  private void parseLine(String[] f) {
    if (openZone != null) {
      addEra(f, 0);
      return;
    }
    switch (f[0]) {
      case "Rule" -> {
        int from = Integer.parseInt(f[2]);
        int to =
            switch (f[3]) {
              case "only" -> from;
              case "max" -> Integer.MAX_VALUE;
              default -> Integer.parseInt(f[3]);
            };
        rules
            .computeIfAbsent(f[1], k -> new ArrayList<>())
            .add(
                new Rule(
                    from, to, month(f[5]), Day.parse(f[6]), Clock.parse(f[7]), duration(f[8])));
      }
      case "Zone" -> {
        openZone = new ArrayList<>();
        zones.put(f[1], openZone);
        addEra(f, 2);
      }
      case "Link" -> links.put(f[2], f[1]);
      default -> throw new IllegalArgumentException("Unknown line type " + f[0]);
    }
  }

  private void addEra(String[] f, int at) {
    String ruleField = f[at + 1];
    boolean fixed = ruleField.matches("-|-?\\d.*");
    LocalDate until = null;
    if (f.length > at + 3) {
      Month month = f.length > at + 4 ? month(f[at + 4]) : Month.JANUARY;
      Day day = f.length > at + 5 ? Day.parse(f[at + 5]) : Day.FIRST;
      until = day.in(Integer.parseInt(f[at + 3]), month);
    }
    Clock time = f.length > at + 6 ? Clock.parse(f[at + 6]) : Clock.MIDNIGHT;
    openZone.add(
        new Era(
            duration(f[at]),
            fixed ? null : ruleField,
            fixed ? duration(ruleField) : 0,
            until,
            time));
    if (until == null) {
      openZone = null;
    }
  }

  Map<String, ZoneRules> compile() {
    Map<String, ZoneRules> compiled = new TreeMap<>();
    zones.forEach(
        (name, eras) -> {
          try {
            compiled.put(name, compile(eras));
          } catch (RuntimeException e) {
            throw new IllegalArgumentException("Cannot compile zone " + name, e);
          }
        });
    Map<String, ZoneRules> all = new TreeMap<>(compiled);
    for (String link : links.keySet()) {
      String target = link;
      // A link may point at another link; the hop limit turns a cycle into an error.
      for (int hops = 0; links.containsKey(target) && hops <= links.size(); hops++) {
        target = links.get(target);
      }
      if (!compiled.containsKey(target)) {
        throw new IllegalArgumentException("Link " + link + " has no zone behind it");
      }
      all.put(link, compiled.get(target));
    }
    return all;
  }

  private ZoneRules compile(List<Era> eras) {
    Timeline timeline = new Timeline(eras.get(0));
    long start = Long.MIN_VALUE;
    for (Era era : eras) {
      int save =
          era.ruleName == null
              ? timeline.add(start, era.standard, era.fixedSave)
              : runRules(timeline, era, start);
      start = era.until(save);
    }
    return timeline.toRules();
  }

  /** Applies one era's named rules and returns the daylight saving in force when it ends. */
  private int runRules(Timeline timeline, Era era, long start) {
    List<Rule> named = rules.get(era.ruleName);
    if (named == null) {
      throw new IllegalArgumentException("Unknown rule " + era.ruleName);
    }
    int firstYear = named.stream().mapToInt(Rule::from).min().orElseThrow();
    int lastYear;
    if (era.last()) {
      lastYear = named.stream().mapToInt(Rule::settledYear).max().orElseThrow();
      if (start != Long.MIN_VALUE) {
        lastYear =
            Math.max(lastYear, LocalDateTime.ofEpochSecond(start, 0, ZoneOffset.UTC).getYear());
      }
      // One full year of the yearly pattern, so java.time's repeating rules start from it.
      lastYear++;
    } else {
      lastYear = era.untilDate.getYear();
    }

    int save = 0;
    boolean started = start == Long.MIN_VALUE;
    for (int year = firstYear; year <= lastYear; year++) {
      List<Rule> due = new ArrayList<>();
      for (Rule rule : named) {
        if (rule.from <= year && year <= rule.to) {
          due.add(rule);
        }
      }
      while (!due.isEmpty()) {
        int y = year;
        int before = save;
        Rule next =
            due.stream()
                .min(Comparator.comparingLong(r -> r.epochIn(y, era.standard, before)))
                .orElseThrow();
        due.remove(next);
        long at = next.epochIn(year, era.standard, save);
        if (at >= era.until(save)) {
          break;
        }
        if (at > start && !started) {
          timeline.add(start, era.standard, save);
          started = true;
        }
        save = next.save;
        if (at >= start) {
          timeline.add(at, era.standard, save);
          started = true;
        }
      }
    }
    if (!started) {
      timeline.add(start, era.standard, save);
    }
    if (era.last()) {
      timeline.repeat(named.stream().filter(Rule::perpetual).toList(), era.standard);
    }
    return save;
  }

  /** From {@code epoch} on, clocks show UTC plus this offset. */
  private record Step(long epoch, int offset) {}

  /** Collects changes in time order and hands them to java.time. */
  private static final class Timeline {
    private final int firstStandard;
    private final int firstWall;
    private final List<Step> standard = new ArrayList<>();
    private final List<Step> wall = new ArrayList<>();
    private final List<ZoneOffsetTransitionRule> yearly = new ArrayList<>();

    Timeline(Era first) {
      firstStandard = first.standard;
      firstWall = first.standard + first.fixedSave;
    }

    /** Records the offsets in force from {@code epoch}, and returns {@code save} unchanged. */
    int add(long epoch, int standardOffset, int save) {
      if (epoch != Long.MIN_VALUE) {
        standard.add(new Step(epoch, standardOffset));
        addWall(new Step(epoch, standardOffset + save));
      }
      return save;
    }

    /**
     * When a zone line ends and a named rule takes effect at the same clock reading, tz source
     * means one change, not two. Like zic, fold the second into the first if local time has not
     * moved on since the first. Buenos Aires on 1999-10-03 is an example.
     */
    private void addWall(Step next) {
      if (!wall.isEmpty()) {
        int last = wall.size() - 1;
        Step previous = wall.get(last);
        int before = last == 0 ? firstWall : wall.get(last - 1).offset;
        if (next.epoch + previous.offset <= previous.epoch + before) {
          wall.set(last, new Step(previous.epoch, next.offset));
          return;
        }
      }
      wall.add(next);
    }

    void repeat(List<Rule> perpetual, int standardSeconds) {
      List<Rule> ordered =
          perpetual.stream().sorted(Comparator.comparing((Rule r) -> r.month)).toList();
      for (int i = 0; i < ordered.size(); i++) {
        int saveBefore = ordered.get((i + ordered.size() - 1) % ordered.size()).save;
        if (saveBefore != ordered.get(i).save) {
          yearly.add(ordered.get(i).toJava(standardSeconds, saveBefore));
        }
      }
    }

    ZoneRules toRules() {
      return ZoneRules.of(
          ZoneOffset.ofTotalSeconds(firstStandard),
          ZoneOffset.ofTotalSeconds(firstWall),
          transitions(firstStandard, standard),
          transitions(firstWall, wall),
          yearly);
    }

    private static List<ZoneOffsetTransition> transitions(int first, List<Step> steps) {
      List<ZoneOffsetTransition> result = new ArrayList<>();
      int offset = first;
      for (Step step : steps) {
        if (step.offset != offset) {
          ZoneOffset before = ZoneOffset.ofTotalSeconds(offset);
          result.add(
              ZoneOffsetTransition.of(
                  LocalDateTime.ofEpochSecond(step.epoch, 0, before),
                  before,
                  ZoneOffset.ofTotalSeconds(step.offset)));
          offset = step.offset;
        }
      }
      return result;
    }
  }

  private static String trimLast(String text) {
    return text.substring(0, text.length() - 1);
  }

  private static Month month(String text) {
    String prefix = text.toUpperCase(Locale.ROOT);
    for (Month month : Month.values()) {
      if (prefix.length() >= 3 && month.name().startsWith(prefix)) {
        return month;
      }
    }
    throw new IllegalArgumentException("Unknown month " + text);
  }

  private static DayOfWeek parseWeekday(String text) {
    String prefix = text.toUpperCase(Locale.ROOT);
    for (DayOfWeek day : DayOfWeek.values()) {
      if (prefix.length() >= 3 && day.name().startsWith(prefix)) {
        return day;
      }
    }
    throw new IllegalArgumentException("Unknown weekday " + text);
  }

  /** Reads "-", "0", "1:00", "-7:33:52". */
  private static int duration(String text) {
    if (text.equals("-")) {
      return 0;
    }
    boolean negative = text.startsWith("-");
    String[] parts = (negative ? text.substring(1) : text).split(":", -1);
    int seconds = 0;
    int unit = 3600;
    for (String part : parts) {
      if (unit == 0) {
        throw new IllegalArgumentException("Bad duration " + text);
      }
      seconds += Integer.parseInt(part) * unit;
      unit /= 60;
    }
    return negative ? -seconds : seconds;
  }
}
