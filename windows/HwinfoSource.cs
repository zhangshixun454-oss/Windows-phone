using Hwinfo.SharedMemory;
using System.Security.Cryptography;
using System.Text;

namespace PCMonitor;

// Adapter to HWiNFO shared memory. Prefer the sensor type supplied by HWiNFO;
// use the unit only as a fallback for older or partially populated readings.
sealed class HwinfoSource : IDisposable
{
    static readonly Encoding StrictUtf8 = new UTF8Encoding(false, true);
    static readonly Encoding Latin1;
    static readonly Encoding Windows1252;
    static readonly Encoding Gbk;

    static HwinfoSource()
    {
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
        Latin1 = StrictEncoding(28591);
        Windows1252 = StrictEncoding(1252);
        Gbk = StrictEncoding(936);
    }

    static Encoding StrictEncoding(int codePage) => Encoding.GetEncoding(codePage,
        EncoderFallback.ExceptionFallback, DecoderFallback.ExceptionFallback);
    static bool IsHan(char c) => c is >= '\u3400' and <= '\u4dbf' or >= '\u4e00' and <= '\u9fff';

    static string FixName(string text)
    {
        if (string.IsNullOrEmpty(text) || text.All(c => c <= 0x7f) || text.Any(IsHan)) return text;
        foreach (var western in new[] { Latin1, Windows1252 })
        {
            byte[] bytes;
            try { bytes = western.GetBytes(text); }
            catch (EncoderFallbackException) { continue; }
            try
            {
                string decoded = StrictUtf8.GetString(bytes);
                if (decoded.Any(IsHan) && StrictUtf8.GetBytes(decoded).SequenceEqual(bytes)) return decoded;
            }
            catch (DecoderFallbackException) { }
            try
            {
                string decoded = Gbk.GetString(bytes);
                if (decoded.Count(IsHan) >= 2 && !decoded.Any(char.IsControl) && Gbk.GetBytes(decoded).SequenceEqual(bytes))
                    return decoded;
            }
            catch (DecoderFallbackException) { }
            catch (EncoderFallbackException) { }
        }
        return text;
    }

    static string FixUnit(string? text)
    {
        string unit = (text ?? "").Trim().Replace("℃", "°C", StringComparison.Ordinal)
            .Replace("° C", "°C", StringComparison.Ordinal);
        if (unit.Equals("C", StringComparison.OrdinalIgnoreCase)) return "°C";
        if (unit.Equals("Â°C", StringComparison.OrdinalIgnoreCase)) return "°C";
        return unit;
    }

    static string ReadingTypeName(SensorType type) => type switch
    {
        SensorType.Temp => "Temperature",
        SensorType.Volt => "Voltage",
        SensorType.Fan => "Fan",
        SensorType.Current => "Current",
        SensorType.Power => "Power",
        SensorType.Clock => "Clock",
        SensorType.Usage => "Load",
        _ => ""
    };

    static string TypeFromUnit(string unit) => unit.ToUpperInvariant() switch
    {
        "°C" => "Temperature",
        "%" => "Load",
        "RPM" => "Fan",
        "V" or "MV" => "Voltage",
        "A" or "MA" => "Current",
        "W" or "MW" => "Power",
        "MHZ" or "GHZ" or "KHZ" => "Clock",
        "GB" or "GIB" or "TB" or "TIB" => "Data",
        "MB" or "MIB" or "KB" or "KIB" or "B" => "SmallData",
        _ => ""
    };

    static string DefaultUnit(string type) => type switch
    {
        "Temperature" => "°C",
        "Load" => "%",
        "Fan" => "RPM",
        "Voltage" => "V",
        "Current" => "A",
        "Power" => "W",
        "Clock" => "MHz",
        _ => ""
    };

    static string NormalizeSensorLabel(string value) =>
        new string((value ?? "").Where(char.IsLetterOrDigit).ToArray()).ToLowerInvariant();

    static string HardwareCategory(string hardware, string label)
    {
        string h = (hardware ?? "").Trim().ToLowerInvariant();
        string n = NormalizeSensorLabel(label);
        if (h.StartsWith("gpu", StringComparison.Ordinal) || h.Contains("radeon") ||
            h.Contains("geforce") || h.Contains("nvidia") || h.Contains("graphics")) return "gpu";
        // HWiNFO may expose CPU Package as a reading even when the group label is not prefixed with CPU.
        if (h.StartsWith("cpu", StringComparison.Ordinal) || h.Contains("processor") ||
            n.Contains("cpupackage") || n.Contains("cpu封装")) return "cpu";
        // DIMM/SPD Hub temperature rows must be categorized as RAM, not Other.
        if (h.Contains("dimm") || h.Contains("ddr") || h.Contains("spd hub") ||
            h.Contains("memory module") || n.Contains("spdhub")) return "ram";
        return "other";
    }

    readonly SharedMemoryReader reader = new();
    object? lastPoll;
    long lastChanged = Environment.TickCount64;

    public List<Metric> Read()
    {
        if (!reader.TryReadLocal(out var result))
            throw new InvalidOperationException("请启动 HWiNFO64 传感器窗口并开启 Shared Memory Support。");
        object poll = result.PollTime;
        var now = DateTimeOffset.UtcNow;
        if (poll is DateTimeOffset dto && (now - dto).TotalSeconds > 15 ||
            poll is DateTime dt && (now - new DateTimeOffset(dt)).TotalSeconds > 15)
            throw new InvalidOperationException("HWiNFO 数据已过期，请检查共享内存和传感器刷新设置。");
        if (!Equals(lastPoll, poll)) { lastPoll = poll; lastChanged = Environment.TickCount64; }
        if (Environment.TickCount64 - lastChanged > 15000)
            throw new InvalidOperationException("HWiNFO 已超过 15 秒未更新，请检查共享内存是否关闭或到期。");

        var output = new List<Metric>();
        var used = new Dictionary<string, int>();
        foreach (var r in result.Readings)
        {
            double value = r.Value;
            if (!double.IsFinite(value)) continue;

            string unit = FixUnit(r.Unit);
            string type = ReadingTypeName(r.ReadingType);
            if (type.Length == 0) type = TypeFromUnit(unit);
            if (type.Length == 0) continue;
            if (unit.Length == 0) unit = DefaultUnit(type);

            switch (unit.ToUpperInvariant())
            {
                case "C": case "℃": case "°C": unit = "°C"; break;
                case "MV": unit = "V"; value /= 1000; break;
                case "MA": unit = "A"; value /= 1000; break;
                case "MW": unit = "W"; value /= 1000; break;
                case "GHZ": unit = "MHz"; value *= 1000; break;
                case "KHZ": unit = "MHz"; value /= 1000; break;
                case "MHZ": unit = "MHz"; break;
                case "RPM": unit = "RPM"; break;
                case "V": unit = "V"; break;
                case "A": unit = "A"; break;
                case "W": unit = "W"; break;
            }

            string hardwareRaw = !string.IsNullOrWhiteSpace(r.Sensor.NameUser) ? r.Sensor.NameUser : r.Sensor.NameOrig;
            string labelRaw = !string.IsNullOrWhiteSpace(r.LabelUser) ? r.LabelUser : r.LabelOrig;
            string hardware = FixName(hardwareRaw).Trim();
            string label = FixName(labelRaw).Trim();
            if (label.Length == 0) label = type;
            string category = HardwareCategory(hardware, label);
            string normalizedLabel = label.ToLowerInvariant().Replace(" ", "").Replace("-", "");
            if (category == "cpu" && type == "Load" &&
                (normalizedLabel == "totalcpuusage" || normalizedLabel == "cpu总使用率")) label = "CPU Total";
            if (category == "gpu" && type == "Temperature" && normalizedLabel == "gputemperature") label = "GPU Core";
            if (category == "gpu" && type == "Load" && normalizedLabel == "gpucoreload") label = "GPU Core";
            if (type == "Load" && (normalizedLabel == "physicalmemoryload" || normalizedLabel == "physicalmemoryusage"))
            {
                category = "ram";
                label = "Memory";
            }

            // Keep the existing ID recipe so saved Android selections remain valid.
            string hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(
                $"{r.Sensor.Id}/{r.Sensor.Instance}/{r.LabelUser}/{r.Unit}")))[..24];
            string key = $"/hwinfo/{category}/{hash}";
            int seq = used.TryGetValue(key, out int count) ? count + 1 : 0;
            used[key] = seq;
            output.Add(new Metric($"{key}/{seq}", label, hardware, type, unit, value));
        }

        if (output.Count == 0) throw new InvalidOperationException("HWiNFO 未提供可显示的传感器数据。");
        return output;
    }

    public void Dispose() => reader.Dispose();
}
