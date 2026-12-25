import { host, mount, signal, Text, View } from "nsh";
import {
  TakuBadge,
  TakuButton,
  TakuCard,
  TakuDivider,
  TakuSurface,
  TakuTokens,
} from "taku-ui";

type CardActions = Record<string, { label?: string }>;

interface MessageParams {
  heading?: string;
  detail?: string;
  sender?: string;
  message?: string;
  say?: string;
  summary?: string;
  kind?: string;
  actions?: CardActions;
}

const rawParams = (host.params as MessageParams | undefined) ?? {};

function App() {
  const heading = signal<string>(rawParams.heading || "Taku Memory");
  const detail = signal<string>(rawParams.detail || "");
  const sender = signal<string>(rawParams.sender || "");
  const incoming = signal<string>(rawParams.message || "");
  const say = signal<string>(rawParams.say || rawParams.summary || "Memory follow-up");
  const kind = signal<string>((rawParams.kind || "NOTICE").toUpperCase());
  const actions = signal<CardActions>(rawParams.actions ?? {});
  const status = signal<string>("");

  const publishState = () => {
    host.call("taku.state", {
      state: { sender: sender(), kind: kind(), status: status() },
      operations: [{ id: "action", description: "Invoke card action" }],
    });
  };

  host.on("taku.data", (payload: { data?: MessageParams }) => {
    const d = payload?.data;
    if (!d) return;
    if (typeof d.heading === "string") heading.set(d.heading);
    if (typeof d.detail === "string") detail.set(d.detail);
    if (typeof d.sender === "string") sender.set(d.sender);
    if (typeof d.message === "string") incoming.set(d.message);
    if (typeof d.say === "string") say.set(d.say);
    if (typeof d.kind === "string") kind.set(d.kind.toUpperCase());
    if (d.actions) actions.set(d.actions);
    publishState();
  });

  host.call("taku.ready", {
    state: { sender: sender(), kind: kind() },
    operations: [{ id: "action", description: "Invoke card action" }],
  });

  // The card's own actions in the order Memory lists them, the main one last: a message has open or
  // hide, then go; a schedule conflict has detail, then draft.
  const buttons = () =>
    Object.entries(actions()).map(([id, action], index, all) => ({
      id,
      label: action.label || id,
      primary: index === all.length - 1,
    }));
  const subtitle = () => detail() || (sender() ? `From ${sender()}` : undefined);

  const trigger = (actionId: string, label: string) => {
    status.set(`Running: ${label}…`);
    publishState();
    host.call("taku.action", { actionId }).then(
      () => {
        status.set(`Done: ${label}`);
        publishState();
      },
      (err: unknown) => {
        const msg = err instanceof Error ? err.message : String(err || "Action unavailable");
        status.set(`Failed: ${msg}`);
        publishState();
      },
    );
  };

  return (
    <TakuSurface padding={12} gap={10}>
      <TakuCard
        title={heading()}
        subtitle={subtitle()}
        trailing={
          kind() === "CONFLICT" ? (
            <TakuBadge label="Conflict" tone="destructive" />
          ) : kind() === "REQUEST" ? (
            <TakuBadge label="Request" tone="brand" />
          ) : (
            <TakuBadge label="Reminder" tone="neutral" />
          )
        }
      >
        {incoming() ? (
          <View
            style={{
              backgroundColor: TakuTokens.colors.surfaceSecondary,
              borderRadius: TakuTokens.radius.md,
              padding: 12,
              gap: 4,
            }}
          >
            {sender() ? (
              <Text style={{ fontSize: 12, fontWeight: "600", color: TakuTokens.colors.textTertiary }}>
                {sender()}
              </Text>
            ) : null}
            <Text style={{ fontSize: 13, color: TakuTokens.colors.textSecondary }}>
              {incoming()}
            </Text>
          </View>
        ) : null}

        <Text style={{ fontSize: 15, fontWeight: "600", color: TakuTokens.colors.textPrimary }}>
          {say()}
        </Text>

        <TakuDivider />
        <View style={{ flexDirection: "row", gap: 8 }}>
          {buttons().map((button) => (
            <View style={{ flex: 1 }}>
              <TakuButton
                label={button.label}
                variant={button.primary ? "brand" : "secondary"}
                compact
                onPress={() => trigger(button.id, button.label)}
              />
            </View>
          ))}
        </View>
        {status() ? (
          <Text style={{ fontSize: 12, color: TakuTokens.colors.textSecondary }}>{status()}</Text>
        ) : null}
      </TakuCard>
    </TakuSurface>
  );
}

mount(App);
