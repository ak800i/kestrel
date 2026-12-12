// The JSON of the fake programs' state files (fake-adb.cs, fake-adb-files.cs, fake-git.cs), which the tests write with
// ConvertTo-Json and read with ConvertFrom-Json. The .NET Framework's JavaScriptSerializer (System.Web.Extensions, which
// New-FakeProgram references) reads and writes it, as ConvertTo-Json does in Windows PowerShell 5.1. FakeJson gives what
// it reads in the forms that ConvertFrom-Json gives: an object as a JsonObject, which keeps the order of its names and
// finds a name regardless of case; an array as a List<object>; a whole number as a long, and any other number as a
// double. It is C# 5, because New-FakeProgram compiles it with the .NET Framework's compiler.
using System;
using System.Collections;
using System.Collections.Generic;
using System.Collections.Specialized;
using System.Globalization;
#if NET
using System.Text.Json;
#else
using System.Web.Script.Serialization;
#endif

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
#if NET
    public static object Parse(string text) {
        using (JsonDocument document = JsonDocument.Parse(text)) {
            return ReadElement(document.RootElement);
        }
    }

    public static string Write(object value) {
        return JsonSerializer.Serialize(Written(value));
    }

    private static object ReadElement(JsonElement value) {
        switch (value.ValueKind) {
            case JsonValueKind.Object:
                JsonObject map = new JsonObject();
                foreach (JsonProperty property in value.EnumerateObject()) map[property.Name] = ReadElement(property.Value);
                return map;
            case JsonValueKind.Array:
                List<object> items = new List<object>();
                foreach (JsonElement item in value.EnumerateArray()) items.Add(ReadElement(item));
                return items;
            case JsonValueKind.String: return value.GetString();
            case JsonValueKind.Number:
                long integer;
                if (value.TryGetInt64(out integer)) return integer;
                return value.GetDouble();
            case JsonValueKind.True: return true;
            case JsonValueKind.False: return false;
            case JsonValueKind.Null: return null;
            default: throw new FormatException("Unsupported JSON value " + value.ValueKind);
        }
    }
#else
    private static readonly JavaScriptSerializer Serializer = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };

    public static object Parse(string text) {
        return Read(Serializer.DeserializeObject(text));
    }

    public static string Write(object value) {
        return Serializer.Serialize(Written(value));
    }
#endif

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

    // What JavaScriptSerializer read, in ConvertFrom-Json's forms.
    private static object Read(object value) {
        IDictionary<string, object> map = value as IDictionary<string, object>;
        if (map != null) {
            JsonObject result = new JsonObject();
            foreach (KeyValuePair<string, object> pair in map) result[pair.Key] = Read(pair.Value);
            return result;
        }
        object[] array = value as object[];
        if (array != null) {
            List<object> result = new List<object>();
            foreach (object item in array) result.Add(Read(item));
            return result;
        }
        if (value is int) return (long)(int)value;
        if (value is decimal) return (double)(decimal)value;
        return value;
    }

    // [value] for JavaScriptSerializer: a JsonObject as a dictionary that keeps the order of its names.
    private static object Written(object value) {
        JsonObject obj = value as JsonObject;
        if (obj != null) {
            OrderedDictionary result = new OrderedDictionary();
            foreach (KeyValuePair<string, object> pair in obj) result[pair.Key] = Written(pair.Value);
            return result;
        }
        if (value is string || !(value is IEnumerable)) return value;
        List<object> items = new List<object>();
        foreach (object item in (IEnumerable)value) items.Add(Written(item));
        return items;
    }
}
