/**
 * Copyright (C) 2026 Igalia S.L.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301 USA
 */

package org.wpewebkit.wpe;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The arguments of a function that WebKit runs in a page, which reach it as variables named after their keys. WebKit
 * passes strings without null characters, numbers, as doubles, and maps of them with string keys, which reach the
 * function as objects, and nothing else. They are flattened in the order of a walk through them, so that the native
 * side builds WebKit's dictionary from a few arrays.
 */
public final class ScriptArguments {
    static final int STRING = 0;
    static final int NUMBER = 1;
    static final int MAP = 2;

    public static final ScriptArguments NONE =
        new ScriptArguments(new ArrayList<>(), new int[0], new ArrayList<>(), new double[0]);

    // WebKit writes the keys of the arguments into the source of the function as the names of its parameters, so any
    // other key would fail to compile, or change the function. The function is async, and its body may be strict.
    private static final Pattern NAME = Pattern.compile("[A-Za-z_$][A-Za-z0-9_$]*");
    private static final Set<String> RESERVED_NAMES = new HashSet<>(
        Arrays.asList("arguments", "await", "break", "case", "catch", "class", "const", "continue", "debugger",
                      "default", "delete", "do", "else", "enum", "eval", "export", "extends", "false", "finally", "for",
                      "function", "if", "implements", "import", "in", "instanceof", "interface", "let", "new", "null",
                      "package", "private", "protected", "public", "return", "static", "super", "switch", "this",
                      "throw", "true", "try", "typeof", "var", "void", "while", "with", "yield"));

    // For each value in the order of the walk: its key, its kind, and its string, or its number, which for a map is the
    // number of its entries, which follow it.
    final String[] keys;
    final int[] kinds;
    final String[] strings;
    final double[] numbers;

    private ScriptArguments(@NonNull List<String> keys, @NonNull int[] kinds, @NonNull List<String> strings,
                            @NonNull double[] numbers) {
        this.keys = keys.toArray(new String[0]);
        this.kinds = kinds;
        this.strings = strings.toArray(new String[0]);
        this.numbers = numbers;
    }

    /**
     * @throws IllegalArgumentException if a key is not a string, a key of {@code arguments} is not the name of a
     *     variable, a value is neither a string, a number nor a map, a key or a string holds a null character, which
     *     ends a string of WebKit's dictionary, or a map holds itself.
     */
    public static @NonNull ScriptArguments of(@NonNull Map<String, ?> arguments) {
        Objects.requireNonNull(arguments, "arguments");
        if (arguments.isEmpty())
            return NONE;
        for (Object key : arguments.keySet()) {
            if (!(key instanceof String) || !NAME.matcher((String)key).matches() || RESERVED_NAMES.contains(key))
                throw new IllegalArgumentException("Not the name of a variable: " + key);
        }
        Walk walk = new Walk();
        walk.add(arguments);
        int size = walk.kinds.size();
        int[] kinds = new int[size];
        double[] numbers = new double[size];
        for (int i = 0; i < size; i++) {
            kinds[i] = walk.kinds.get(i);
            numbers[i] = walk.numbers.get(i);
        }
        return new ScriptArguments(walk.keys, kinds, walk.strings, numbers);
    }

    static final class Walk {
        final List<String> keys = new ArrayList<>();
        final List<Integer> kinds = new ArrayList<>();
        final List<String> strings = new ArrayList<>();
        final List<Double> numbers = new ArrayList<>();
        // The maps from the arguments down to the one being walked, so that one that holds itself ends the walk.
        final Set<Map<?, ?>> path = Collections.newSetFromMap(new IdentityHashMap<>());

        // Adds the entries of the map, each followed by those of the map it holds, if any, and gives their number.
        int add(@NonNull Map<?, ?> map) {
            if (!path.add(map))
                throw new IllegalArgumentException("A map of the arguments holds itself");
            int count = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String))
                    throw new IllegalArgumentException("Not a string key in the arguments: " + entry.getKey());
                String key = (String)entry.getKey();
                if (key.indexOf('\0') >= 0)
                    throw new IllegalArgumentException("A null character in the key " + key);
                Object value = entry.getValue();
                if (value instanceof String) {
                    if (((String)value).indexOf('\0') >= 0)
                        throw new IllegalArgumentException("A null character in the argument " + key);
                    addValue(key, STRING, (String)value, 0);
                } else if (value instanceof Number) {
                    addValue(key, NUMBER, null, ((Number)value).doubleValue());
                } else if (value instanceof Map) {
                    int index = addValue(key, MAP, null, 0);
                    numbers.set(index, (double)add((Map<?, ?>)value));
                } else {
                    throw new IllegalArgumentException("Not a string, a number or a map: the argument " + key + " is " +
                                                       value);
                }
                count++;
            }
            path.remove(map);
            return count;
        }

        private int addValue(@NonNull String key, int kind, String string, double number) {
            keys.add(key);
            kinds.add(kind);
            strings.add(string);
            numbers.add(number);
            return kinds.size() - 1;
        }
    }
}
