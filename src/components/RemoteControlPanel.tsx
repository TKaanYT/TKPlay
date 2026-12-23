import React, { useCallback, useEffect, useMemo, useState } from "react";
import {
  Eye,
  EyeOff,
  KeyRound,
  Loader2,
  Lock,
  ShieldCheck,
  Smartphone,
  Trash2,
  Wifi,
  WifiOff,
} from "lucide-react";
import { api } from "../api";
import type { AppSettings, RemoteStatus } from "../types";

interface Props {
  draft: AppSettings;
  onChange: (patch: Partial<AppSettings>) => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

/** Arayüzdeki anlık güç göstergesi (asıl kural arka uçta denetlenir). */
function passwordStrength(pw: string): { score: number; label: string; color: string } {
  if (!pw) return { score: 0, label: "", color: "" };
  let score = 0;
  if (pw.length >= 8) score++;
  if (pw.length >= 12) score++;
  if (/[a-zçğıöşü]/.test(pw) && /[A-ZÇĞİÖŞÜ]/.test(pw)) score++;
  if (/\d/.test(pw)) score++;
  if (/[^A-Za-z0-9çğıöşüÇĞİÖŞÜ]/.test(pw)) score++;
  if (pw.length < 8) score = Math.min(score, 1);
  const levels = [
    { label: "Çok zayıf", color: "bg-rose-500" },
    { label: "Zayıf", color: "bg-rose-400" },
    { label: "Orta", color: "bg-amber-400" },
    { label: "İyi", color: "bg-lime-400" },
    { label: "Güçlü", color: "bg-emerald-400" },
    { label: "Çok güçlü", color: "bg-emerald-300" },
  ];
  return { score, ...levels[score] };
}

/**
 * Telefondan uzaktan kumanda ayarları. Sunucu ve tüm şifreleme arka uçta (Rust) çalışır;
 * şifre yalnızca belirlenirken bir kez arka uca iletilir, hiçbir yerde düz metin saklanmaz.
 */
export const RemoteControlPanel: React.FC<Props> = ({ draft, onChange, onNotify }) => {
  const [status, setStatus] = useState<RemoteStatus | null>(null);
  const [portInput, setPortInput] = useState(String(draft.remotePort || 47821));
  const [pw, setPw] = useState("");
  const [pw2, setPw2] = useState("");
  const [showPw, setShowPw] = useState(false);
  const [savingPw, setSavingPw] = useState(false);
  const [editingPw, setEditingPw] = useState(false);

  const refresh = useCallback(() => {
    api
      .remoteGetStatus()
      .then(setStatus)
      .catch(() => setStatus(null));
  }, []);

  useEffect(() => {
    refresh();
    const id = window.setInterval(() => !document.hidden && refresh(), 3000);
    return () => window.clearInterval(id);
  }, [refresh]);

  useEffect(() => {
    const id = window.setTimeout(refresh, 1200);
    return () => window.clearTimeout(id);
  }, [draft.remoteEnabled, draft.remotePort, refresh]);

  useEffect(() => {
    setPortInput(String(draft.remotePort || 47821));
  }, [draft.remotePort]);

  const strength = useMemo(() => passwordStrength(pw), [pw]);
  const passwordSet = Boolean(status?.passwordSet);
  const showPwForm = !passwordSet || editingPw;

  const commitPort = () => {
    const n = Number(portInput);
    if (!Number.isInteger(n) || n < 1024 || n > 65000) {
      onNotify("error", "Geçersiz Port", "1024 ile 65000 arasında bir sayı gir.");
      setPortInput(String(draft.remotePort || 47821));
      return;
    }
    if (n !== draft.remotePort) onChange({ remotePort: n });
  };

  const savePassword = async () => {
    if (pw !== pw2) {
      onNotify("error", "Şifreler Aynı Değil", "İki alana aynı şifreyi yaz.");
      return;
    }
    setSavingPw(true);
    try {
      await api.remoteSetPassword(pw);
      setPw("");
      setPw2("");
      setEditingPw(false);
      onNotify(
        "success",
        "Bağlantı Şifresi Kaydedildi",
        passwordSet
          ? "Şifre değişti; eşleşmiş tüm telefonların yeni şifreyle tekrar bağlanması gerekecek."
          : "Telefonlar artık bu şifreyle bağlanabilir."
      );
      refresh();
    } catch (err) {
      onNotify("error", "Şifre Kaydedilemedi", String(err));
    } finally {
      setSavingPw(false);
    }
  };

  const address =
    status && status.running && status.addresses.length > 0
      ? `${status.addresses[0]}:${status.port}`
      : null;

  return (
    <section className="tk-panel rounded-2xl p-5 space-y-5 max-w-4xl">
      <div className="flex items-center gap-2.5">
        <Smartphone className="w-4 h-4" style={{ color: "var(--tk-primary)" }} />
        <div>
          <h3 className="text-sm font-semibold text-white">Telefondan Uzaktan Kumanda</h3>
          <p className="text-[11px] text-slate-400">
            TKPlay mobil uygulaması aynı Wi-Fi ağındayken bilgisayarda çalan parçayı görür ve
            kumanda eder. Mobil uygulama hazır olduğunda bu ayar doğrudan çalışacak.
          </p>
        </div>
      </div>

      <div className="flex items-start gap-2.5 p-3 rounded-xl bg-emerald-500/[0.07] border border-emerald-400/20">
        <ShieldCheck className="w-4 h-4 text-emerald-300 shrink-0 mt-0.5" />
        <p className="text-[11px] text-slate-300">
          Bağlantı uçtan uca şifrelidir. Şifren ağ üzerinden hiç gönderilmez; eşleşme SPAKE2
          ile yapılır, sonraki tüm komutlar cihaza özel 256 bit anahtarla XChaCha20-Poly1305
          ile şifrelenir. Ağı dinleyen biri komutları okuyamaz, değiştiremez, tekrar
          gönderemez; şifreyi deneme yanılmayla bulmaya çalışırsa 5 hatada kilitlenir.
        </p>
      </div>

      {/* Bağlantı şifresi */}
      <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-2.5">
        <div className="flex items-center justify-between gap-2">
          <p className="text-xs font-medium text-white flex items-center gap-1.5">
            <KeyRound className="w-3.5 h-3.5" /> Bağlantı şifresi
          </p>
          {passwordSet && !editingPw && (
            <button
              type="button"
              onClick={() => setEditingPw(true)}
              className="text-[11px] text-slate-300 hover:text-white underline cursor-pointer"
            >
              Şifreyi değiştir
            </button>
          )}
        </div>
        {passwordSet && !editingPw && (
          <p className="text-[11px] text-emerald-300 flex items-center gap-1.5">
            <Lock className="w-3.5 h-3.5" /> Şifre belirlenmiş. Bir telefonu bağlamak için bu şifreyi
            telefonda gir.
            {status?.hostFingerprint && (
              <span className="text-slate-400">
                Bilgisayar kimliği:{" "}
                <span className="font-mono text-white">{status.hostFingerprint}</span>
              </span>
            )}
          </p>
        )}
        {showPwForm && (
          <div className="space-y-2">
            <p className="text-[11px] text-slate-400">
              {passwordSet
                ? "Yeni şifre belirleyince eşleşmiş tüm telefonların erişimi kalkar."
                : "Telefonun bu bilgisayarı kumanda edebilmesi için bir şifre belirle. En az 8 karakter; harf, rakam ve sembol karıştırmak daha güvenli."}
            </p>
            <div className="flex flex-wrap items-center gap-2">
              <div className="relative">
                <input
                  type={showPw ? "text" : "password"}
                  value={pw}
                  onChange={(e) => setPw(e.target.value)}
                  placeholder="Yeni şifre"
                  autoComplete="new-password"
                  className="tk-input h-8 pl-2.5 pr-8 rounded-lg text-xs w-52"
                />
                <button
                  type="button"
                  onClick={() => setShowPw((s) => !s)}
                  title={showPw ? "Gizle" : "Göster"}
                  className="absolute right-2 top-1/2 -translate-y-1/2 text-slate-400 hover:text-white cursor-pointer"
                >
                  {showPw ? <EyeOff className="w-3.5 h-3.5" /> : <Eye className="w-3.5 h-3.5" />}
                </button>
              </div>
              <input
                type={showPw ? "text" : "password"}
                value={pw2}
                onChange={(e) => setPw2(e.target.value)}
                onKeyDown={(e) => e.key === "Enter" && pw.length >= 8 && savePassword()}
                placeholder="Şifre (tekrar)"
                autoComplete="new-password"
                className="tk-input h-8 px-2.5 rounded-lg text-xs w-52"
              />
              <button
                type="button"
                disabled={savingPw || pw.length < 8 || pw !== pw2}
                onClick={savePassword}
                className="tk-btn-accent h-8 px-3.5 rounded-lg text-xs cursor-pointer disabled:opacity-40 flex items-center gap-1.5"
              >
                {savingPw && <Loader2 className="w-3.5 h-3.5 animate-spin" />}
                Kaydet
              </button>
              {passwordSet && (
                <button
                  type="button"
                  onClick={() => {
                    setEditingPw(false);
                    setPw("");
                    setPw2("");
                  }}
                  className="text-[11px] text-slate-400 hover:text-white cursor-pointer"
                >
                  Vazgeç
                </button>
              )}
            </div>
            {pw && (
              <div className="flex items-center gap-2">
                <div className="flex gap-0.5">
                  {[0, 1, 2, 3, 4].map((i) => (
                    <span
                      key={i}
                      className={`h-1.5 w-7 rounded-full ${i < strength.score ? strength.color : "bg-white/10"}`}
                    />
                  ))}
                </div>
                <span className="text-[11px] text-slate-400">{strength.label}</span>
                {pw2 && pw !== pw2 && <span className="text-[11px] text-rose-300">· Şifreler aynı değil</span>}
              </div>
            )}
          </div>
        )}
      </div>

      <label
        className={`flex items-center justify-between p-3 rounded-xl bg-black/25 border border-white/[0.07] ${
          passwordSet ? "cursor-pointer" : "opacity-50 cursor-not-allowed"
        }`}
      >
        <div>
          <p className="text-xs font-medium text-white">Uzaktan kumandayı aç</p>
          <p className="text-[11px] text-slate-400">
            {passwordSet
              ? "Kapalıyken bilgisayar ağa hiçbir bağlantı noktası açmaz. İlk açılışta Windows Güvenlik Duvarı izin isteyebilir: yalnızca “Özel ağlar”a izin ver."
              : "Önce yukarıdan bir bağlantı şifresi belirle."}
          </p>
        </div>
        <input
          type="checkbox"
          disabled={!passwordSet}
          checked={draft.remoteEnabled && passwordSet}
          onChange={(e) => onChange({ remoteEnabled: e.target.checked })}
          className="w-4 h-4 accent-white"
        />
      </label>

      {draft.remoteEnabled && passwordSet && (
        <div className="grid gap-3 sm:grid-cols-2">
          <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-1.5">
            <p className="text-[11px] text-slate-400 flex items-center gap-1.5">
              {status?.running ? (
                <Wifi className="w-3.5 h-3.5 text-emerald-300" />
              ) : (
                <WifiOff className="w-3.5 h-3.5 text-rose-300" />
              )}
              Durum
            </p>
            {!status ? (
              <p className="text-xs text-slate-300 flex items-center gap-1.5">
                <Loader2 className="w-3.5 h-3.5 animate-spin" /> Kontrol ediliyor...
              </p>
            ) : status.running ? (
              <>
                <p className="text-sm font-semibold text-emerald-300">Bağlantı bekleniyor (şifreli)</p>
                <p className="text-[11px] text-slate-400">
                  Bilgisayar: <span className="text-white">{status.hostName}</span>
                </p>
                <p className="text-[11px] text-slate-400">
                  Adres: <span className="font-mono text-white">{address ?? "ağ bulunamadı"}</span>
                </p>
                {status.addresses.length > 1 && (
                  <p className="text-[10px] text-slate-500">
                    Diğer ağlar: {status.addresses.slice(1).map((a) => `${a}:${status.port}`).join(", ")}
                  </p>
                )}
              </>
            ) : (
              <p className="text-sm font-semibold text-rose-300">Başlatılamadı</p>
            )}
            {status && status.lockedSeconds > 0 && (
              <p className="text-[11px] text-amber-300">
                Çok fazla yanlış şifre denendi; eşleşme {status.lockedSeconds} sn kilitli.
              </p>
            )}
            {status?.error && <p className="text-[11px] text-amber-300">{status.error}</p>}
          </div>

          <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-1.5">
            <p className="text-[11px] text-slate-400">Bağlantı noktası (port)</p>
            <input
              type="number"
              min={1024}
              max={65000}
              value={portInput}
              onChange={(e) => setPortInput(e.target.value)}
              onBlur={commitPort}
              onKeyDown={(e) => e.key === "Enter" && commitPort()}
              className="tk-input h-8 px-2.5 rounded-lg text-xs w-32 font-mono"
            />
            <p className="text-[11px] text-slate-400">
              Varsayılan 47821. Otomatik bulma bir sonraki portu ({(draft.remotePort || 47821) + 1}/UDP) kullanır.
            </p>
          </div>

          <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-1.5 sm:col-span-2">
            <p className="text-[11px] text-slate-400">Eşleşmiş cihazlar</p>
            {status && status.devices.length > 0 ? (
              <>
                <ul className="space-y-1">
                  {status.devices.map((d) => (
                    <li key={d.id} className="text-xs text-white flex items-center justify-between gap-2">
                      <span className="truncate">{d.name}</span>
                      <span className="flex items-center gap-2 shrink-0">
                        <span className="text-[10px] text-slate-500">
                          {d.lastSeen
                            ? `son bağlantı ${new Date(d.lastSeen).toLocaleTimeString("tr-TR")}`
                            : `eşleşme ${new Date(d.pairedAt).toLocaleDateString("tr-TR")}`}
                        </span>
                        <button
                          type="button"
                          title="Bu cihazın erişimini kaldır"
                          onClick={async () => {
                            await api.remoteRevokeDevice(d.id);
                            refresh();
                          }}
                          className="text-rose-300 hover:text-rose-200 cursor-pointer"
                        >
                          <Trash2 className="w-3.5 h-3.5" />
                        </button>
                      </span>
                    </li>
                  ))}
                </ul>
                <button
                  type="button"
                  onClick={async () => {
                    await api.remoteRevokeAll();
                    refresh();
                    onNotify("success", "Eşleşmeler Kaldırıldı", "Telefonların yeniden şifreyle bağlanması gerekecek.");
                  }}
                  className="text-[11px] text-rose-300 hover:text-rose-200 flex items-center gap-1 cursor-pointer"
                >
                  <Trash2 className="w-3.5 h-3.5" /> Tüm eşleşmeleri kaldır
                </button>
              </>
            ) : (
              <p className="text-xs text-slate-500">Henüz eşleşmiş bir telefon yok.</p>
            )}
          </div>
        </div>
      )}
    </section>
  );
};
