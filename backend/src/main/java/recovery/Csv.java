package recovery;

import java.io.*;
import java.util.*;
import java.util.function.BiConsumer;

/** RFC 4180 with LF also accepted. Locations are logical record numbers including the header. */
final class Csv {
    static final class Invalid extends IllegalArgumentException {
        final String code;
        final int row;
        Invalid(String code, int row) {
            super(code + "@" + row);
            this.code = code;
            this.row = row;
        }
    }

    static void read(String text, int columns, BiConsumer<Integer,List<String>> accept) {
        scan(text, columns, (row, fields, start, end) -> accept.accept(row, fields));
    }

    private interface RecordConsumer {
        void accept(int row, List<String> fields, int start, int end);
    }

    static String excerpt(String text, int columns, int number) {
        return excerpts(text, columns, Set.of(number)).get(number);
    }

    static Map<Integer,String> excerpts(String text, int columns, Set<Integer> numbers) {
        var result = new HashMap<Integer,String>();
        scan(text, columns, (row, fields, start, end) -> {
            if (numbers.contains(row)) result.put(row, text.substring(start, end));
        });
        for (int number : numbers)
            if (!result.containsKey(number)) throw new Invalid("MISSING_RECORD", number);
        return result;
    }

    private static void scan(String text, int columns, RecordConsumer accept) {
        int row = 1, start = 0;
        var fields = new ArrayList<String>();
        var value = new StringBuilder();
        boolean quoted = false, closed = false;
        for (int i = 0; i <= text.length(); i++) {
            boolean eof = i == text.length();
            char ch = eof ? '\n' : text.charAt(i);
            if (quoted) {
                if (eof) throw new Invalid("UNCLOSED_QUOTE", row);
                if (ch != '"') value.append(ch);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    value.append('"');
                    i++;
                } else {
                    closed = true;
                    quoted = false;
                }
            } else if (ch == ',' || ch == '\r' || ch == '\n') {
                if (eof && fields.isEmpty() && value.isEmpty() && !closed) break;
                fields.add(value.toString());
                value.setLength(0);
                closed = false;
                if (fields.size() > columns) throw new Invalid("COLUMN_COUNT", row);
                if (ch == ',') continue;
                int end = i;
                if (ch == '\r' && (i + 1 == text.length() || text.charAt(++i) != '\n'))
                    throw new Invalid("LINE_END", row);
                if (fields.size() != columns) throw new Invalid("COLUMN_COUNT", row);
                accept.accept(row++, List.copyOf(fields), start, end);
                start = i + 1;
                fields.clear();
            } else if (closed) throw new Invalid("AFTER_QUOTE", row);
            else if (ch == '"') {
                if (!value.isEmpty()) throw new Invalid("QUOTE", row);
                quoted = true;
            } else value.append(ch);
        }
        if (row == 1) throw new Invalid("HEADER", 1);
    }
}
