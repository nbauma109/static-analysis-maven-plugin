package example;

import java.util.Arrays;
import java.util.List;

// The redundant array creations are the input of the cleanup under test.
@SuppressWarnings({"java:S1659", "java:S3878", "java:S9439"})
public class ArrayInitializers {

    String[] field = new String[] {"a"};

    int[] empty = new int[0];

    Object[] widened = new String[] {"b"};

    int[] sized = new int[2];

    int[] shorthand = {1};

    List<String> use() {
        int[] first = new int[] {1}, second = new int[] {2};
        int[][] nested = new int[][] {new int[] {first[0], second[0]}};
        field = new String[] {"c"};
        return Arrays.asList(new String[] {String.valueOf(nested.length)});
    }

    char[] returned() {
        return new char[] {'d'};
    }
}
