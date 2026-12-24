package java.time;

import java.io.Serializable;

/**
 * A date-time without a time-zone in the ISO-8601 calendar system,
 * such as {@code 2026-12-24T12:34:56}.
 *
 * <p>This is a lightweight implementation for the JX JavaOS runtime.
 * It stores the date and time as proleptic Gregorian year, month, day,
 * hour, minute, second and nanosecond fields.</p>
 */
public final class LocalDateTime
    implements Comparable<LocalDateTime>, Serializable
{
    private static final long serialVersionUID = 6207766400415563566L;

    private static final int MIN_YEAR = -999999999;
    private static final int MAX_YEAR = 999999999;

    private final int year;
    private final int month;
    private final int dayOfMonth;
    private final int hour;
    private final int minute;
    private final int second;
    private final int nanoOfSecond;

    private LocalDateTime(int year, int month, int dayOfMonth,
                         int hour, int minute, int second, int nanoOfSecond)
    {
        this.year = year;
        this.month = month;
        this.dayOfMonth = dayOfMonth;
        this.hour = hour;
        this.minute = minute;
        this.second = second;
        this.nanoOfSecond = nanoOfSecond;
    }

    // ------------------------------------------------------------------
    // Factories
    // ------------------------------------------------------------------

    public static LocalDateTime now()
    {
        return ofEpochMillis(System.currentTimeMillis());
    }

    public static LocalDateTime of(int year, int month, int dayOfMonth,
                                   int hour, int minute)
    {
        return of(year, month, dayOfMonth, hour, minute, 0, 0);
    }

    public static LocalDateTime of(int year, int month, int dayOfMonth,
                                   int hour, int minute, int second)
    {
        return of(year, month, dayOfMonth, hour, minute, second, 0);
    }

    public static LocalDateTime of(int year, int month, int dayOfMonth,
                                   int hour, int minute, int second,
                                   int nanoOfSecond)
    {
        validate(year, month, dayOfMonth, hour, minute, second, nanoOfSecond);
        return new LocalDateTime(year, month, dayOfMonth, hour, minute,
                                 second, nanoOfSecond);
    }

    /**
     * Obtains an instance from an ISO-8601 local date-time string such as
     * {@code 2026-12-24T12:34}, {@code 2026-12-24T12:34:56} or
     * {@code 2026-12-24T12:34:56.123456789}.
     */
    public static LocalDateTime parse(CharSequence text)
    {
        if (text == null)
            throw new NullPointerException("text");
        String s = text.toString();
        int t = s.indexOf('T');
        if (t < 0)
            t = s.indexOf(' ');
        if (t < 0)
            throw new IllegalArgumentException("Invalid date-time: " + s);

        String datePart = s.substring(0, t);
        String timePart = s.substring(t + 1);
        if (timePart.endsWith("Z"))
            timePart = timePart.substring(0, timePart.length() - 1);

        int yEnd = datePart.indexOf('-', 1);
        if (yEnd < 0)
            throw new IllegalArgumentException("Invalid date-time: " + s);
        int mEnd = datePart.indexOf('-', yEnd + 1);
        if (mEnd < 0)
            throw new IllegalArgumentException("Invalid date-time: " + s);

        int year = parseInt(datePart.substring(0, yEnd), "year");
        int month = parseInt(datePart.substring(yEnd + 1, mEnd), "month");
        int day = parseInt(datePart.substring(mEnd + 1), "day");

        int hour = 0;
        int minute = 0;
        int second = 0;
        int nano = 0;

        int colon1 = timePart.indexOf(':');
        if (colon1 < 0)
            throw new IllegalArgumentException("Invalid time: " + timePart);
        hour = parseInt(timePart.substring(0, colon1), "hour");
        String rest = timePart.substring(colon1 + 1);
        int colon2 = rest.indexOf(':');
        if (colon2 < 0) {
            minute = parseInt(rest, "minute");
        } else {
            minute = parseInt(rest.substring(0, colon2), "minute");
            String secPart = rest.substring(colon2 + 1);
            int dot = secPart.indexOf('.');
            if (dot < 0) {
                second = parseInt(secPart, "second");
            } else {
                second = parseInt(secPart.substring(0, dot), "second");
                String frac = secPart.substring(dot + 1);
                int digits = frac.length();
                if (digits == 0 || digits > 9)
                    throw new IllegalArgumentException("Invalid fraction: " + frac);
                int value = parseInt(frac, "fraction");
                for (int i = digits; i < 9; i++)
                    value *= 10;
                nano = value;
            }
        }
        return of(year, month, day, hour, minute, second, nano);
    }

    private static int parseInt(String s, String what)
    {
        if (s.length() == 0)
            throw new IllegalArgumentException("Invalid " + what);
        int start = 0;
        boolean neg = false;
        if (s.charAt(0) == '-') {
            neg = true;
            start = 1;
        } else if (s.charAt(0) == '+') {
            start = 1;
        }
        if (start == s.length())
            throw new IllegalArgumentException("Invalid " + what);
        int value = 0;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9')
                throw new IllegalArgumentException("Invalid " + what);
            value = value * 10 + (c - '0');
        }
        return neg ? -value : value;
    }

    // ------------------------------------------------------------------
    // Calendar helpers
    // ------------------------------------------------------------------

    private static void validate(int year, int month, int day,
                                 int hour, int minute, int second, int nano)
    {
        if (year < MIN_YEAR || year > MAX_YEAR)
            throw new IllegalArgumentException("Invalid year: " + year);
        if (month < 1 || month > 12)
            throw new IllegalArgumentException("Invalid month: " + month);
        int dim = daysInMonth(year, month);
        if (day < 1 || day > dim)
            throw new IllegalArgumentException("Invalid day: " + day);
        if (hour < 0 || hour > 23)
            throw new IllegalArgumentException("Invalid hour: " + hour);
        if (minute < 0 || minute > 59)
            throw new IllegalArgumentException("Invalid minute: " + minute);
        if (second < 0 || second > 59)
            throw new IllegalArgumentException("Invalid second: " + second);
        if (nano < 0 || nano > 999999999)
            throw new IllegalArgumentException("Invalid nano: " + nano);
    }

    private static boolean isLeapYear(int year)
    {
        return year % 4 == 0 && (year % 100 != 0 || year % 400 == 0);
    }

    private static int daysInMonth(int year, int month)
    {
        switch (month) {
        case 2:
            return isLeapYear(year) ? 29 : 28;
        case 4:
        case 6:
        case 9:
        case 11:
            return 30;
        default:
            return 31;
        }
    }

    private long toEpochDay()
    {
        long y = year;
        int m = month;
        y -= m <= 2 ? 1 : 0;
        long era = (y >= 0 ? y : y - 399) / 400;
        long yoe = y - era * 400;
        long doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + dayOfMonth - 1;
        long doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    private static LocalDateTime ofEpochDay(long epochDay, int hour,
                                            int minute, int second, int nano)
    {
        long z = epochDay + 719468;
        long era = (z >= 0 ? z : z - 146096) / 146097;
        long doe = z - era * 146097;
        long yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        long y = yoe + era * 400;
        long doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        long mp = (5 * doy + 2) / 153;
        int d = (int)(doy - (153 * mp + 2) / 5 + 1);
        int m = (int)(mp + (mp < 10 ? 3 : -9));
        y += (m <= 2) ? 1 : 0;
        return new LocalDateTime((int)y, m, d, hour, minute, second, nano);
    }

    private static long floorDiv(long x, long y)
    {
        long q = x / y;
        if ((x ^ y) < 0 && q * y != x)
            q--;
        return q;
    }

    private static LocalDateTime ofEpochMillis(long epochMillis)
    {
        long days = floorDiv(epochMillis, 86400000L);
        long msOfDay = epochMillis - days * 86400000L;
        int nano = (int)((msOfDay % 1000L) * 1000000L);
        long secOfDay = msOfDay / 1000L;
        int hour = (int)(secOfDay / 3600L);
        int minute = (int)((secOfDay % 3600L) / 60L);
        int second = (int)(secOfDay % 60L);
        return ofEpochDay(days, hour, minute, second, nano);
    }

    // ------------------------------------------------------------------
    // Getters
    // ------------------------------------------------------------------

    public int getYear() { return year; }
    public int getMonthValue() { return month; }
    public int getDayOfMonth() { return dayOfMonth; }
    public int getHour() { return hour; }
    public int getMinute() { return minute; }
    public int getSecond() { return second; }
    public int getNano() { return nanoOfSecond; }

    public int getDayOfYear()
    {
        int doy = dayOfMonth;
        for (int m = 1; m < month; m++)
            doy += daysInMonth(year, m);
        return doy;
    }

    // ------------------------------------------------------------------
    // Withers
    // ------------------------------------------------------------------

    public LocalDateTime withYear(int newYear)
    {
        if (newYear < MIN_YEAR || newYear > MAX_YEAR)
            throw new IllegalArgumentException("Invalid year: " + newYear);
        int d = dayOfMonth;
        int max = daysInMonth(newYear, month);
        if (d > max)
            d = max;
        validate(newYear, month, d, hour, minute, second, nanoOfSecond);
        return new LocalDateTime(newYear, month, d, hour, minute,
                                 second, nanoOfSecond);
    }

    public LocalDateTime withMonth(int newMonth)
    {
        if (newMonth < 1 || newMonth > 12)
            throw new IllegalArgumentException("Invalid month: " + newMonth);
        int d = dayOfMonth;
        int max = daysInMonth(year, newMonth);
        if (d > max)
            d = max;
        validate(year, newMonth, d, hour, minute, second, nanoOfSecond);
        return new LocalDateTime(year, newMonth, d, hour, minute,
                                 second, nanoOfSecond);
    }

    public LocalDateTime withDayOfMonth(int newDay)
    {
        validate(year, month, newDay, hour, minute, second, nanoOfSecond);
        return new LocalDateTime(year, month, newDay, hour, minute,
                                 second, nanoOfSecond);
    }

    public LocalDateTime withHour(int newHour)
    {
        validate(year, month, dayOfMonth, newHour, minute, second, nanoOfSecond);
        return new LocalDateTime(year, month, dayOfMonth, newHour, minute,
                                 second, nanoOfSecond);
    }

    public LocalDateTime withMinute(int newMinute)
    {
        validate(year, month, dayOfMonth, hour, newMinute, second, nanoOfSecond);
        return new LocalDateTime(year, month, dayOfMonth, hour, newMinute,
                                 second, nanoOfSecond);
    }

    public LocalDateTime withSecond(int newSecond)
    {
        validate(year, month, dayOfMonth, hour, minute, newSecond, nanoOfSecond);
        return new LocalDateTime(year, month, dayOfMonth, hour, minute,
                                 newSecond, nanoOfSecond);
    }

    public LocalDateTime withNano(int newNano)
    {
        validate(year, month, dayOfMonth, hour, minute, second, newNano);
        return new LocalDateTime(year, month, dayOfMonth, hour, minute,
                                 second, newNano);
    }

    // ------------------------------------------------------------------
    // Arithmetic
    // ------------------------------------------------------------------

    public LocalDateTime plusYears(long years)
    {
        if (years == 0)
            return this;
        long newYear = (long)year + years;
        if (newYear < MIN_YEAR || newYear > MAX_YEAR)
            throw new IllegalArgumentException("Invalid year: " + newYear);
        return withYear((int)newYear);
    }

    public LocalDateTime minusYears(long years)
    {
        return plusYears(-years);
    }

    public LocalDateTime plusMonths(long months)
    {
        if (months == 0)
            return this;
        long total = (long)year * 12L + (month - 1) + months;
        long newYear = floorDiv(total, 12L);
        int newMonth = (int)(total - newYear * 12L) + 1;
        if (newYear < MIN_YEAR || newYear > MAX_YEAR)
            throw new IllegalArgumentException("Invalid year: " + newYear);
        return withYear((int)newYear).withMonth(newMonth);
    }

    public LocalDateTime minusMonths(long months)
    {
        return plusMonths(-months);
    }

    public LocalDateTime plusWeeks(long weeks)
    {
        return plusDays(weeks * 7L);
    }

    public LocalDateTime minusWeeks(long weeks)
    {
        return plusDays(-weeks * 7L);
    }

    public LocalDateTime plusDays(long days)
    {
        if (days == 0)
            return this;
        return ofEpochDay(toEpochDay() + days, hour, minute, second,
                          nanoOfSecond);
    }

    public LocalDateTime minusDays(long days)
    {
        return plusDays(-days);
    }

    public LocalDateTime plusHours(long hours)
    {
        return plusSeconds(hours * 3600L);
    }

    public LocalDateTime minusHours(long hours)
    {
        return plusHours(-hours);
    }

    public LocalDateTime plusMinutes(long minutes)
    {
        return plusSeconds(minutes * 60L);
    }

    public LocalDateTime minusMinutes(long minutes)
    {
        return plusMinutes(-minutes);
    }

    public LocalDateTime plusSeconds(long seconds)
    {
        if (seconds == 0)
            return this;
        long secondOfDay = hour * 3600L + minute * 60L + second;
        long total = secondOfDay + seconds;
        long dayShift = floorDiv(total, 86400L);
        int newSecondOfDay = (int)(total - dayShift * 86400L);
        LocalDateTime d = plusDays(dayShift);
        return new LocalDateTime(d.year, d.month, d.dayOfMonth,
                                 newSecondOfDay / 3600,
                                 (newSecondOfDay % 3600) / 60,
                                 newSecondOfDay % 60,
                                 nanoOfSecond);
    }

    public LocalDateTime minusSeconds(long seconds)
    {
        return plusSeconds(-seconds);
    }

    public LocalDateTime plusNanos(long nanos)
    {
        if (nanos == 0)
            return this;
        long totalNano = (long)nanoOfSecond + nanos;
        long carrySeconds = floorDiv(totalNano, 1000000000L);
        int newNano = (int)(totalNano - carrySeconds * 1000000000L);
        if (carrySeconds == 0)
            return new LocalDateTime(year, month, dayOfMonth, hour, minute,
                                     second, newNano);
        LocalDateTime s = plusSeconds(carrySeconds);
        return new LocalDateTime(s.year, s.month, s.dayOfMonth, s.hour,
                                 s.minute, s.second, newNano);
    }

    public LocalDateTime minusNanos(long nanos)
    {
        return plusNanos(-nanos);
    }

    // ------------------------------------------------------------------
    // Comparison
    // ------------------------------------------------------------------

    public boolean isBefore(LocalDateTime other)
    {
        return compareTo(other) < 0;
    }

    public boolean isAfter(LocalDateTime other)
    {
        return compareTo(other) > 0;
    }

    public boolean isEqual(LocalDateTime other)
    {
        return compareTo(other) == 0;
    }

    @Override
    public int compareTo(LocalDateTime other)
    {
        if (other == null)
            throw new NullPointerException("other");
        if (year != other.year)
            return year < other.year ? -1 : 1;
        if (month != other.month)
            return month < other.month ? -1 : 1;
        if (dayOfMonth != other.dayOfMonth)
            return dayOfMonth < other.dayOfMonth ? -1 : 1;
        if (hour != other.hour)
            return hour < other.hour ? -1 : 1;
        if (minute != other.minute)
            return minute < other.minute ? -1 : 1;
        if (second != other.second)
            return second < other.second ? -1 : 1;
        if (nanoOfSecond != other.nanoOfSecond)
            return nanoOfSecond < other.nanoOfSecond ? -1 : 1;
        return 0;
    }

    @Override
    public boolean equals(Object obj)
    {
        if (this == obj)
            return true;
        if (!(obj instanceof LocalDateTime))
            return false;
        LocalDateTime other = (LocalDateTime)obj;
        return year == other.year
            && month == other.month
            && dayOfMonth == other.dayOfMonth
            && hour == other.hour
            && minute == other.minute
            && second == other.second
            && nanoOfSecond == other.nanoOfSecond;
    }

    @Override
    public int hashCode()
    {
        int h = 17;
        h = 31 * h + year;
        h = 31 * h + month;
        h = 31 * h + dayOfMonth;
        h = 31 * h + hour;
        h = 31 * h + minute;
        h = 31 * h + second;
        h = 31 * h + nanoOfSecond;
        return h;
    }

    @Override
    public String toString()
    {
        StringBuilder sb = new StringBuilder(32);
        appendYear(sb, year);
        sb.append('-');
        append2(sb, month);
        sb.append('-');
        append2(sb, dayOfMonth);
        sb.append('T');
        append2(sb, hour);
        sb.append(':');
        append2(sb, minute);
        if (second != 0 || nanoOfSecond != 0) {
            sb.append(':');
            append2(sb, second);
            if (nanoOfSecond != 0) {
                sb.append('.');
                if (nanoOfSecond % 1000000 == 0)
                    append3(sb, nanoOfSecond / 1000000);
                else if (nanoOfSecond % 1000 == 0)
                    append6(sb, nanoOfSecond / 1000);
                else
                    append9(sb, nanoOfSecond);
            }
        }
        return sb.toString();
    }

    private static void appendYear(StringBuilder sb, int y)
    {
        if (y < 0) {
            sb.append('-');
            y = -y;
        }
        if (y < 1000) {
            sb.append('0');
            if (y < 100)
                sb.append('0');
            if (y < 10)
                sb.append('0');
        }
        sb.append(y);
    }

    private static void append2(StringBuilder sb, int v)
    {
        if (v < 10)
            sb.append('0');
        sb.append(v);
    }

    private static void append3(StringBuilder sb, int v)
    {
        if (v < 100)
            sb.append('0');
        if (v < 10)
            sb.append('0');
        sb.append(v);
    }

    private static void append6(StringBuilder sb, int v)
    {
        if (v < 100000)
            sb.append('0');
        if (v < 10000)
            sb.append('0');
        if (v < 1000)
            sb.append('0');
        append3(sb, v);
    }

    private static void append9(StringBuilder sb, int v)
    {
        if (v < 100000000)
            sb.append('0');
        if (v < 10000000)
            sb.append('0');
        if (v < 1000000)
            sb.append('0');
        append6(sb, v);
    }
}
