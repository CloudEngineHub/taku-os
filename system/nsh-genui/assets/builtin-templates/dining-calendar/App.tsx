import { host, mount, signal, Text, View } from "nsh";
import { TakuBadge, TakuButton, TakuCard, TakuSurface, TakuTokens } from "taku-ui";

interface CalendarDay {
  weekday: string;
  day: number;
  selected: boolean;
}

interface CalendarParams {
  month?: string;
  days?: CalendarDay[];
  restaurant?: string;
  time?: string;
  address?: string;
}

const OPEN = { id: "open-calendar", description: "Open the saved event in Google Calendar" };
const rawParams = (host.params as CalendarParams | undefined) ?? {};

function App() {
  const event = signal<CalendarParams>(rawParams);
  const status = signal<string>("");

  const snapshot = () => ({
    state: {
      restaurant: event().restaurant ?? "",
      time: event().time ?? "",
      address: event().address ?? "",
      status: status(),
    },
    operations: [OPEN],
  });
  const publishState = () => {
    host.call("taku.state", snapshot());
  };

  host.on("taku.data", (payload: { data?: CalendarParams }) => {
    if (!payload?.data) return;
    event.set({ ...event(), ...payload.data });
    publishState();
  });

  host.call("taku.ready", snapshot());

  const open = () => {
    status.set("");
    host.call("taku.action", { actionId: OPEN.id }).then(publishState, (err: unknown) => {
      status.set(err instanceof Error ? err.message : String(err || "Action unavailable"));
      publishState();
    });
  };

  const panel = {
    backgroundColor: TakuTokens.colors.surfaceSecondary,
    borderRadius: TakuTokens.radius.lg,
    padding: 12,
  };

  return (
    <TakuSurface padding={12} gap={10}>
      <TakuCard title="Google Calendar" trailing={<TakuBadge label="Added" tone="positive" />}>
        <View style={{ ...panel, gap: 10 }}>
          <Text
            style={{ fontSize: 15, fontWeight: "600", textAlign: "center", color: TakuTokens.colors.textPrimary }}
          >
            {event().month ?? ""}
          </Text>
          <View style={{ flexDirection: "row", gap: 4 }}>
            {(event().days ?? []).map((date) => (
              <View style={{ flex: 1, alignItems: "center", gap: 6 }}>
                <Text style={{ fontSize: 12, color: TakuTokens.colors.textTertiary }}>{date.weekday}</Text>
                <Text
                  style={{
                    fontSize: 15,
                    fontWeight: "600",
                    color: date.selected ? TakuTokens.colors.brand : TakuTokens.colors.textPrimary,
                  }}
                >
                  {String(date.day)}
                </Text>
              </View>
            ))}
          </View>
        </View>
        <View style={{ ...panel, gap: 6 }}>
          <Text style={{ fontSize: 18, fontWeight: "700", color: TakuTokens.colors.textPrimary }}>
            {event().restaurant ?? ""}
          </Text>
          <Text style={{ fontSize: 13, color: TakuTokens.colors.textSecondary }}>{event().time ?? ""}</Text>
          <Text style={{ fontSize: 13, color: TakuTokens.colors.textSecondary }}>{event().address ?? ""}</Text>
        </View>
        <TakuButton label="View event" variant="brand" onPress={open} />
        {status() ? (
          <Text style={{ fontSize: 12, color: TakuTokens.colors.destructive }}>{status()}</Text>
        ) : null}
      </TakuCard>
    </TakuSurface>
  );
}

mount(App);
