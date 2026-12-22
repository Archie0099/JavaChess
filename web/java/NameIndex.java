import java.io.*;
import java.util.*;

/** Build step: turns openings.txt into "position hash, name" lines, so the page need not replay 3,700 openings. */
public class NameIndex {
    public static void main(String[] a) throws IOException {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(a[0]), "UTF-8")) {
            for (Map.Entry<Long, String> e : new Book().names().entrySet()) w.write(String.format("%016x %s\n", e.getKey(), e.getValue()));
        }
    }
}
