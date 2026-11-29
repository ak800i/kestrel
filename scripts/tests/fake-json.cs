// The JSON of the fake programs' state files (fake-adb.cs, fake-adb-files.cs), which the tests write with ConvertTo-Json
// and read with ConvertFrom-Json. An object reads as a JsonObject, which keeps the order of its names and finds a name
// regardless of case, as ConvertFrom-Json's objects do; an array as a List<object>; a number as a long or a double. It is
// C# 5, because New-FakeProgram compiles it with the .NET Framework's compiler.
using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Text;

public class JsonObject : IEnumerable<KeyValuePair<string, object>> {
    private readonly List<string> names = new List<string>();
    private readonly Dictionary<string, object> values = new Dictionary<string, object>(StringComparer.OrdinalIgnoreCase);

    public bool Contains(string name) { return values.ContainsKey(name); }

    // The value of the name, or null when the object does not have it.
    public object this[string name] {
        get { object value; return values.TryGetValue(name, out value) ? value : null; }
        set {
            if (!values.ContainsKey(name)) names.Add(name);
            values[name] = value;
        }
    }

    public void Remove(string name) {
        if (!values.ContainsKey(name)) return;
        values.Remove(name);
        names.RemoveAll(n => string.Equals(n, name, StringComparison.OrdinalIgnoreCase));
    }

    public List<string> Names { get { return new List<string>(names); } }

    public IEnumerator<KeyValuePair<string, object>> GetEnumerator() {
        foreach (string name in names) yield return new KeyValuePair<string, object>(name, values[name]);
    }

    IEnumerator IEnumerable.GetEnumerator() { return GetEnumerator(); }
}

public static class FakeJson {
    public static object Parse(string text) {
        int at = 0;
        object value = ReadValue(text, ref at);
        SkipSpace(text, ref at);
        if (at != text.Length) throw new FormatException("Unexpected text after the JSON value at " + at);
        return value;
    }

    public static string Write(object value) {
        StringBuilder builder = new StringBuilder();
        WriteValue(builder, value);
        return builder.ToString();
    }

    // The value as PowerShell's [string] gives it: '' for null, True or False for a boolean.
    public static string Text(object value) {
        if (value == null) return "";
        if (value is bool) return (bool)value ? "True" : "False";
        if (value is double) return ((double)value).ToString("R", CultureInfo.InvariantCulture);
        if (value is long) return ((long)value).ToString(CultureInfo.InvariantCulture);
        return value.ToString();
    }

    // Whether PowerShell takes the value as true: not null, false, 0 or ''.
    public static bool Truthy(object value) {
        if (value == null) return false;
        if (value is bool) return (bool)value;
        if (value is long) return (long)value != 0;
        if (value is double) return (double)value != 0;
        if (value is string) return ((string)value).Length > 0;
        return true;
    }

    // The value as a whole number, as PowerShell's [int] gives it; 0 for null.
    public static int Number(object value) {
        if (value == null) return 0;
        if (value is long) return (int)(long)value;
        if (value is double) return (int)Math.Round((double)value, MidpointRounding.ToEven);
        if (value is bool) return (bool)value ? 1 : 0;
        return int.Parse(value.ToString(), CultureInfo.InvariantCulture);
    }

    // The value as a list of texts, as @($value) gives it: an array's items, or the value alone; without nulls, and
    // without empty texts when $dropEmpty.
    public static List<string> Texts(object value, bool dropEmpty) {
        List<string> texts = new List<string>();
        IList list = value as IList;
        IEnumerable items = list != null ? (IEnumerable)list : new object[] { value };
        foreach (object item in items) {
            if (item == null) continue;
            string text = Text(item);
            if (dropEmpty && !Truthy(item)) continue;
            texts.Add(text);
        }
        return texts;
    }

    private static void SkipSpace(string text, ref int at) {
        while (at < text.Length && char.IsWhiteSpace(text[at])) at++;
    }

    private static object ReadValue(string text, ref int at) {
        SkipSpace(text, ref at);
        if (at >= text.Length) throw new FormatException("The JSON ends early");
        char c = text[at];
        if (c == '{') {
            JsonObject result = new JsonObject();
            at++;
            SkipSpace(text, ref at);
            if (text[at] == '}') { at++; return result; }
            while (true) {
                SkipSpace(text, ref at);
                string name = ReadString(text, ref at);
                SkipSpace(text, ref at);
                Expect(text, ref at, ':');
                result[name] = ReadValue(text, ref at);
                SkipSpace(text, ref at);
                if (text[at] == ',') { at++; continue; }
                Expect(text, ref at, '}');
                return result;
            }
        }
        if (c == '[') {
            List<object> result = new List<object>();
            at++;
            SkipSpace(text, ref at);
            if (text[at] == ']') { at++; return result; }
            while (true) {
                result.Add(ReadValue(text, ref at));
                SkipSpace(text, ref at);
                if (text[at] == ',') { at++; continue; }
                Expect(text, ref at, ']');
                return result;
            }
        }
        if (c == '"') return ReadString(text, ref at);
        if (Word(text, ref at, "true")) return true;
        if (Word(text, ref at, "false")) return false;
        if (Word(text, ref at, "null")) return null;
        int start = at;
        while (at < text.Length && "+-0123456789.eE".IndexOf(text[at]) >= 0) at++;
        string number = text.Substring(start, at - start);
        long whole;
        if (long.TryParse(number, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out whole)) return whole;
        return double.Parse(number, NumberStyles.Float, CultureInfo.InvariantCulture);
    }

    private static bool Word(string text, ref int at, string word) {
        if (string.CompareOrdinal(text, at, word, 0, word.Length) != 0) return false;
        at += word.Length;
        return true;
    }

    private static void Expect(string text, ref int at, char c) {
        if (at >= text.Length || text[at] != c) throw new FormatException("Expected '" + c + "' at " + at);
        at++;
    }

    private static string ReadString(string text, ref int at) {
        Expect(text, ref at, '"');
        StringBuilder builder = new StringBuilder();
        while (text[at] != '"') {
            char c = text[at++];
            if (c != '\\') { builder.Append(c); continue; }
            char escaped = text[at++];
            switch (escaped) {
                case 'b': builder.Append('\b'); break;
                case 'f': builder.Append('\f'); break;
                case 'n': builder.Append('\n'); break;
                case 'r': builder.Append('\r'); break;
                case 't': builder.Append('\t'); break;
                case 'u':
                    builder.Append((char)int.Parse(text.Substring(at, 4), NumberStyles.HexNumber, CultureInfo.InvariantCulture));
                    at += 4;
                    break;
                default: builder.Append(escaped); break;
            }
        }
        at++;
        return builder.ToString();
    }

    private static void WriteValue(StringBuilder builder, object value) {
        if (value == null) { builder.Append("null"); return; }
        if (value is bool) { builder.Append((bool)value ? "true" : "false"); return; }
        if (value is int || value is long || value is double) { builder.Append(Text(value is int ? (long)(int)value : value)); return; }
        string text = value as string;
        if (text != null) { WriteString(builder, text); return; }
        JsonObject obj = value as JsonObject;
        if (obj != null) {
            builder.Append('{');
            bool first = true;
            foreach (KeyValuePair<string, object> pair in obj) {
                if (!first) builder.Append(',');
                first = false;
                WriteString(builder, pair.Key);
                builder.Append(':');
                WriteValue(builder, pair.Value);
            }
            builder.Append('}');
            return;
        }
        IEnumerable items = value as IEnumerable;
        if (items != null) {
            builder.Append('[');
            bool first = true;
            foreach (object item in items) {
                if (!first) builder.Append(',');
                first = false;
                WriteValue(builder, item);
            }
            builder.Append(']');
            return;
        }
        throw new ArgumentException("No JSON for a " + value.GetType().Name);
    }

    private static void WriteString(StringBuilder builder, string text) {
        builder.Append('"');
        foreach (char c in text) {
            switch (c) {
                case '"': builder.Append("\\\""); break;
                case '\\': builder.Append("\\\\"); break;
                case '\n': builder.Append("\\n"); break;
                case '\r': builder.Append("\\r"); break;
                case '\t': builder.Append("\\t"); break;
                default:
                    if (c < ' ') builder.Append("\\u").Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                    else builder.Append(c);
                    break;
            }
        }
        builder.Append('"');
    }
}
