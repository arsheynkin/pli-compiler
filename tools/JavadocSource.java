import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Copies a source tree for javadoc (run by javadoc.sh): java tools/JavadocSource.java SRC DEST.
 *
 * plic's comments are written as plain text ("p <= 21", "<name attr=...>"), which javadoc would read as HTML.
 * In the copy, each '<', '>' and '&' inside a doc comment becomes an entity, except the HTML tags the
 * comments use on purpose (&lt;p&gt;, &lt;li&gt;, &lt;tt&gt;, ...). The sources themselves are not changed.
 */
public class JavadocSource {
    private static final Pattern COMMENT = Pattern.compile("/\\*\\*(.*?)\\*/", Pattern.DOTALL);
    private static final Pattern TAG = Pattern.compile(
            "</?(?:p|li|ul|ol|tt|br|b|i|em|code|pre|a|table|tr|td|th|dl|dt|dd|h[1-6]|blockquote|sup|sub|strong)(?=[\\s>/])",
            Pattern.CASE_INSENSITIVE);

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            System.err.println("usage: java tools/JavadocSource.java SRC DEST");
            System.exit(2);
        }
        Path src = Path.of(args[0]), dest = Path.of(args[1]);
        List<Path> files;
        try (Stream<Path> s = Files.walk(src)) {
            files = s.filter(Files::isRegularFile).collect(Collectors.toList());
        }
        int comments = 0;
        for (Path p : files) {
            Path q = dest.resolve(src.relativize(p));
            Files.createDirectories(q.getParent());
            if (!p.toString().endsWith(".java")) {
                Files.copy(p, q, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                continue;
            }
            String text = Files.readString(p, StandardCharsets.UTF_8);
            Matcher m = COMMENT.matcher(text);
            StringBuilder out = new StringBuilder();
            while (m.find()) {
                comments++;
                m.appendReplacement(out, Matcher.quoteReplacement("/**" + escape(m.group(1)) + "*/"));
            }
            m.appendTail(out);
            Files.writeString(q, out, StandardCharsets.UTF_8);
        }
        System.out.println("javadoc sources: " + files.size() + " files, " + comments + " doc comments");
    }

    /** the comment's text with its plain-text '<', '>' and '&' as entities; its HTML tags kept */
    static String escape(String body) {
        StringBuilder out = new StringBuilder(body.length() + 16);
        boolean inTag = false; // between the '<' of a kept tag and its '>'
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '&') {
                out.append("&amp;");
            } else if (c == '<') {
                if (TAG.matcher(body).region(i, body.length()).lookingAt()) {
                    inTag = true;
                    out.append(c);
                } else {
                    out.append("&lt;");
                }
            } else if (c == '>') {
                out.append(inTag ? ">" : "&gt;");
                inTag = false;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }
}
