using Hwinfo.SharedMemory;
using System.Security.Cryptography;
using System.Text;

namespace PCMonitor;

/// <summary>
/// Adapter for Hwinfo.SharedMemory.Net 2.1.0, the last package line that targets .NET 6 / Windows 7.
/// The legacy package exposes group labels and raw readings rather than the newer Sensor object model.
/// </summary>
sealed class HwinfoSource : IDisposable
{
    readonly SharedMemoryReader reader = new();

    public List<Metric> Read()
    {
        var output = new List<Metric>();
        var used = new Dictionary<string, int>();
        foreach (var r in reader.ReadLocal())
        {
            double value = r.Value;
            if (!double.IsFinite(value)) continue;
            string unit = (r.Unit ?? "").Trim().Replace("℃", "°C").Replace("° C", "°C");
            if (unit.Equals("C", StringComparison.OrdinalIgnoreCase)) unit = "°C";
            string rawType = r.Type.ToString();
            string type = rawType switch
            {
                "SensorTypeTemp" => "Temperature",
                "SensorTypeVolt" => "Voltage",
                "SensorTypeFan" => "Fan",
                "SensorTypePower" => "Power",
                "SensorTypeClock" => "Clock",
                "SensorTypeUsage" => "Load",
                _ => unit.ToUpperInvariant() switch
                {
                    "°C" or "C" => "Temperature", "%" => "Load", "RPM" => "Fan",
                    "V" or "MV" => "Voltage", "W" or "MW" => "Power",
                    "MHZ" or "GHZ" => "Clock", "GB" or "GIB" => "Data",
                    "MB" or "MIB" or "KB" or "KIB" => "SmallData", _ => ""
                }
            };
            if (type.Length == 0) continue;
            switch (unit.ToUpperInvariant())
            {
                case "C": unit = "°C"; break;
                case "MV": unit = "V"; value /= 1000; break;
                case "MW": unit = "W"; value /= 1000; break;
                case "GHZ": unit = "MHz"; value *= 1000; break;
                case "MHZ": unit = "MHz"; break;
            }
            string hardware = string.IsNullOrWhiteSpace(r.GroupLabelUser) ? r.GroupLabelOrig : r.GroupLabelUser;
            string label = string.IsNullOrWhiteSpace(r.LabelUser) ? r.LabelOrig : r.LabelUser;
            hardware = string.IsNullOrWhiteSpace(hardware) ? "HWiNFO" : hardware.Trim();
            label = string.IsNullOrWhiteSpace(label) ? type : label.Trim();
            if (unit.Length == 0) unit = type switch { "Temperature" => "°C", "Load" => "%", "Fan" => "RPM", "Voltage" => "V", "Power" => "W", "Clock" => "MHz", _ => "" };
            string h = hardware.ToLowerInvariant(), n = label.ToLowerInvariant();
            string normalizedName = new string(n.Where(char.IsLetterOrDigit).ToArray());
            string category = h.StartsWith("gpu") || h.Contains("radeon") || h.Contains("geforce") ? "gpu" :
                h.StartsWith("cpu") || h.Contains("processor") || normalizedName.Contains("cpupackage") || normalizedName.Contains("cpu封装") ? "cpu" :
                h.Contains("dimm") || h.Contains("ddr") || h.Contains("spd hub") || h.Contains("memory module") || normalizedName.Contains("spdhub") ? "ram" : "other";
            if (category == "cpu" && type == "Load" && n == "total cpu usage") label = "CPU Total";
            if (category == "gpu" && type == "Temperature" && n == "gpu temperature") label = "GPU Core";
            if (category == "gpu" && type == "Load" && n == "gpu core load") label = "GPU Core";
            if (type == "Load" && n == "physical memory load") { category = "ram"; label = "Memory"; }
            string hashInput = $"{r.GroupId}/{r.GroupInstanceId}/{r.Id}/{r.Index}/{r.LabelUser}/{r.Unit}";
            string hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(hashInput)))[..24];
            string key = $"/hwinfo/{category}/{hash}";
            int seq = used.TryGetValue(key, out int count) ? count + 1 : 0;
            used[key] = seq;
            output.Add(new Metric($"{key}/{seq}", label.Trim(), hardware.Trim(), type, unit, value));
        }
        if (output.Count == 0)
            throw new InvalidOperationException("HWiNFO 未提供可显示的传感器数据。请启动 HWiNFO64 并开启 Shared Memory Support。");
        return output;
    }

    public void Dispose() => reader.Dispose();
}
