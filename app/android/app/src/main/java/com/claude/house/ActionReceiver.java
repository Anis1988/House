package com.claude.house;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Runs the bedtime alarm and scene timers in the background, with the app closed. */
public class ActionReceiver extends BroadcastReceiver {
    // One worker so widget taps and the alarms run in order.
    static final ExecutorService worker = Executors.newSingleThreadExecutor();

    @Override
    public void onReceive(Context ctx, Intent intent) {
        Context app = ctx.getApplicationContext();
        if (Widgets.ACTION.equals(intent.getAction())) {
            String op = intent.getStringExtra("op"), arg = intent.getStringExtra("arg");
            PendingResult result = goAsync();
            worker.execute(() -> {
                try {
                    Widgets.handle(app, op == null ? "" : op, arg == null ? "" : arg);
                } finally {
                    result.finish();
                }
            });
            return;
        }
        if (WifiLog.ACTION_NET_CHECK.equals(intent.getAction()) || VacationMode.ACTION.equals(intent.getAction())) {
            boolean net = WifiLog.ACTION_NET_CHECK.equals(intent.getAction());
            PendingResult result = goAsync();
            new Thread(() -> {
                try {
                    if (net) WifiLog.checkInternet(app); else VacationMode.step(app);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (NestTimer.ACTION.equals(intent.getAction())) {
            PendingResult result = goAsync();
            worker.execute(() -> {
                try {
                    NestTimer.fire(app);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            });
            return;
        }
        if (NestWatch.ACTION_TICK.equals(intent.getAction()) || NestWatch.ACTION_RING.equals(intent.getAction())) {
            boolean ring = NestWatch.ACTION_RING.equals(intent.getAction());
            PendingResult result = goAsync();
            new Thread(() -> {
                try {
                    if (ring) NestWatch.ring(app); else NestWatch.tick(app);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (Presence.ACTION_NET.equals(intent.getAction()) || Presence.ACTION_CHECK.equals(intent.getAction())) {
            PendingResult result = goAsync();
            new Thread(() -> {
                try {
                    Presence.evaluate(app);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (WifiWatch.ACTION.equals(intent.getAction())) {
            PendingResult result = goAsync();
            // Own thread: a sweep takes ~15 s and shouldn't hold up widget taps.
            new Thread(() -> {
                try {
                    WifiWatch.check(app);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (RouterControl.ACTION_TIMER.equals(intent.getAction()) || RouterControl.ACTION_BLOCK.equals(intent.getAction())) {
            boolean timer = RouterControl.ACTION_TIMER.equals(intent.getAction());
            String mac = intent.getStringExtra("mac"), name = intent.getStringExtra("name");
            PendingResult result = goAsync();
            new Thread(() -> {
                try {
                    if (timer) RouterControl.fire(app);
                    else WifiWatch.blockFromAlert(app, mac, name);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (PcLink.ACTION_WAKE.equals(intent.getAction())) {
            PendingResult result = goAsync();
            new Thread(() -> {
                try {
                    PcLink.fireWake(app);
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (HomeAuto.ACTION_TV.equals(intent.getAction())) {
            PendingResult result = goAsync();
            new Thread(() -> {
                try {
                    HomeAuto.tvCheck(app);
                } catch (Exception ignored) {
                } finally {
                    result.finish();
                }
            }).start();
            return;
        }
        if (SceneOffs.ACTION.equals(intent.getAction())) {
            PendingResult result = goAsync();
            worker.execute(() -> {
                try {
                    SceneOffs.fire(app);
                } finally {
                    result.finish();
                }
            });
            return;
        }
        if (SceneTimers.ACTION.equals(intent.getAction())) {
            PendingResult result = goAsync();
            worker.execute(() -> {
                try {
                    SceneTimers.fire(app);
                    LightsWidget.redraw(app);
                } finally {
                    result.finish();
                }
            });
            return;
        }
        if (!Bedtime.ACTION.equals(intent.getAction())) return;
        PendingResult result = goAsync();
        worker.execute(() -> {
            try {
                Lifx.setPower(app, null, false, 3000);
                LightsWidget.redraw(app);
            } finally {
                Bedtime.schedule(app);
                result.finish();
            }
        });
    }
}
