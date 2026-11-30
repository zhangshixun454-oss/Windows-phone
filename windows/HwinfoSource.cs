using Hwinfo.SharedMemory;
using System.Security.Cryptography;
using System.Text;

namespace PCMonitor;

// Adapter to the publicly published NuGet binary; no proprietary memory layout embedded.
sealed class HwinfoSource : IDisposable
{
    // HWiNFO may publish localized labels in ANSI as well as UTF-8.
    // Repair reversible mojibake only, and preserve the raw strings used by V1.1 IDs.
    static readonly Encoding StrictUtf8 = new UTF8Encoding(false, true);
    static readonly Encoding Latin1;
    static readonly Encoding Windows1252;
    static readonly Encoding Gbk;

    static HwinfoSource()
    {
        Encoding.RegisterProvider(CodePagesEncodingProvider.Instance);
        Latin1 = StrictEncoding(28591);
        Windows1252 = StrictEncoding(1252);
        Gbk = StrictEncoding(936);    }
    static Encoding StrictEncoding(int codePage) => Encoding.GetEncoding(codePage,
        EncoderFallback.ExceptionFallback, DecoderFallback.ExceptionFallback);
    static bool IsHan(char c) => c is >= '\u3400' and <= '\u4dbf' or >= '\u4e00' and <= '\u9fff';

    static string FixName(string text)
    {
        // Never re-encode already readable Chinese or plain ASCII.
        if (text.All(c => c <= 0x7f) || text.Any(IsHan)) return text;
        foreach (var western in new[] { Latin1, Windows1252 })
        {
            byte[] bytes;
            try { bytes = western.GetBytes(text); }
            catch (EncoderFallbackException) { continue; }
            // If the bytes are valid UTF-8 and contain Han text, prefer that.
            try
            {
                string decoded = StrictUtf8.GetString(bytes);
                if (decoded.Any(IsHan) && StrictUtf8.GetBytes(decoded).SequenceEqual(bytes))
                    return decoded;
            }
            catch (DecoderFallbackException) { }
            // Simplified Chinese ANSI (CP936/GBK), e.g. µçÑ¹ -> 电压.
            // Require at least two Han characters, exact round-trip and no controls
            // to reduce the risk of corrupting legitimate Western names.
            try
            {
                string decoded = Gbk.GetString(bytes);
                if (decoded.Count(IsHan) >= 2 && !decoded.Any(char.IsControl) &&
                    Gbk.GetBytes(decoded).SequenceEqual(bytes)) return decoded;
            }
            catch (DecoderFallbackException) { }
            catch (EncoderFallbackException) { }
        }
        return text;
    }

    static string FixUnit(string text) => text.Trim() switch
    {
        "Â°C" or "Â° C" or "° C" => "°C",
        _ => text.Trim()
    };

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
        var used = new Dictionary<string,int>();
        foreach (var r in result.Readings)
        {
            double v = r.Value;
            if (!double.IsFinite(v)) continue;
            string unit = FixUnit(r.Unit);
            string? type = unit.ToUpperInvariant() switch
            {
                "°C" or "C" => "Temperature", "%" => "Load", "RPM" => "Fan",
                "V" or "MV" => "Voltage", "W" or "MW" => "Power",
                "MHZ" or "GHZ" => "Clock", "GB" or "GIB" => "Data",
                "MB" or "MIB" or "KB" or "KIB" => "SmallData", _ => null
            };
            if (type == null) continue;
            switch (unit.ToUpperInvariant())
            {
                case "C": unit = "°C"; break;
                case "MV": unit = "V"; v /= 1000; break;
                case "MW": unit = "W"; v /= 1000; break;
                case "GHZ": unit = "MHz"; v *= 1000; break;
                case "MHZ": unit = "MHz"; break;
                case "RPM": unit = "RPM"; break;
                case "V": unit = "V"; break;
                case "W": unit = "W"; break;
                // Preserve original capacity unit, including binary vs decimal.
            }
            string hardware = r.Sensor.NameUser.Trim();
            string label = r.LabelUser.Trim();
            if (label.Length == 0) continue;
            string h = hardware.ToLowerInvariant(), n = label.ToLowerInvariant();
            string category = h.StartsWith("gpu") ? "gpu" : h.StartsWith("cpu") ? "cpu" : "other";
            if (category == "cpu" && type == "Load" && n == "total cpu usage") label = "CPU Total";
            if (category == "gpu" && type == "Temperature" && n == "gpu temperature") label = "GPU Core";
            if (category == "gpu" && type == "Load" && n == "gpu core load") label = "GPU Core";
            if (type == "Load" && n == "physical memory load") { category = "ram"; label = "Memory"; }
            // Source-specific IDs; do not identify different readings as the same sensor.
            string hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes($"{r.Sensor.Id}/{r.Sensor.Instance}/{r.LabelUser}/{r.Unit}")))[..24];
            string key = $"/hwinfo/{category}/{hash}";
            int seq = used.TryGetValue(key, out int count) ? count + 1 : 0;
            used[key] = seq;
            output.Add(new Metric($"{key}/{seq}", FixName(label), FixName(hardware), type, unit, v));
        }
        if (output.Count == 0) throw new InvalidOperationException("HWiNFO 未提供可显示的传感器数据。");
        return output;
    }
    public void Dispose() => reader.Dispose();
}
