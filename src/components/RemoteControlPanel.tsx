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
import { locale, tx } from "../i18n";

interface Props {
  draft: AppSettings;
  onChange: (patch: Partial<AppSettings>) => void;
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

/** Live strength meter in the interface (the real rule is checked in the backend). */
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
    { label: tx("Very weak", "Çok zayıf"), color: "bg-rose-500" },
    { label: tx("Weak", "Zayıf"), color: "bg-rose-400" },
    { label: tx("Fair", "Orta"), color: "bg-amber-400" },
    { label: tx("Good", "İyi"), color: "bg-lime-400" },
    { label: tx("Strong", "Güçlü"), color: "bg-emerald-400" },
    { label: tx("Very strong", "Çok güçlü"), color: "bg-emerald-300" },
  ];
  return { score, ...levels[score] };
}

/**
 * Settings for the remote control from the phone. The server and all encryption run in the backend (Rust);
 * the password is sent to the backend once, when it is set, and is never stored as plain text.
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
      onNotify("error", tx("Invalid Port", "Geçersiz Port"), tx("Enter a number between 1024 and 65000.", "1024 ile 65000 arasında bir sayı gir."));
      setPortInput(String(draft.remotePort || 47821));
      return;
    }
    if (n !== draft.remotePort) onChange({ remotePort: n });
  };

  const savePassword = async () => {
    if (pw !== pw2) {
      onNotify("error", tx("Passwords Don't Match", "Şifreler Aynı Değil"), tx("Type the same password in both boxes.", "İki alana aynı şifreyi yaz."));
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
        tx("Connection Password Saved", "Bağlantı Şifresi Kaydedildi"),
        passwordSet
          ? tx("The password changed; every paired phone has to connect again with the new one.", "Şifre değişti; eşleşmiş tüm telefonların yeni şifreyle tekrar bağlanması gerekecek.")
          : tx("Phones can now connect with this password.", "Telefonlar artık bu şifreyle bağlanabilir.")
      );
      refresh();
    } catch (err) {
      onNotify("error", tx("Couldn't Save Password", "Şifre Kaydedilemedi"), String(err));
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
          <h3 className="text-sm font-semibold text-white">{tx("Remote Control from Your Phone", "Telefondan Uzaktan Kumanda")}</h3>
          <p className="text-[11px] text-slate-400">
            {tx("When the TKPlay mobile app is on the same Wi-Fi, it shows and controls what is playing on this PC. This setting will work as soon as the mobile app is ready.", "TKPlay mobil uygulaması aynı Wi-Fi ağındayken bilgisayarda çalan parçayı görür ve kumanda eder. Mobil uygulama hazır olduğunda bu ayar doğrudan çalışacak.")}
          </p>
        </div>
      </div>

      <div className="flex items-start gap-2.5 p-3 rounded-xl bg-emerald-500/[0.07] border border-emerald-400/20">
        <ShieldCheck className="w-4 h-4 text-emerald-300 shrink-0 mt-0.5" />
        <p className="text-[11px] text-slate-300">
          {tx("The connection is end-to-end encrypted. Your password is never sent over the network; pairing uses SPAKE2, and every command after that is encrypted with XChaCha20-Poly1305 and a 256-bit key for that device. Someone listening on the network can't read, change or replay commands, and guessing the password locks after 5 wrong tries.", "Bağlantı uçtan uca şifrelidir. Şifren ağ üzerinden hiç gönderilmez; eşleşme SPAKE2 ile yapılır, sonraki tüm komutlar cihaza özel 256 bit anahtarla XChaCha20-Poly1305 ile şifrelenir. Ağı dinleyen biri komutları okuyamaz, değiştiremez, tekrar gönderemez; şifreyi deneme yanılmayla bulmaya çalışırsa 5 hatada kilitlenir.")}
        </p>
      </div>

      {/* Connection password */}
      <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-2.5">
        <div className="flex items-center justify-between gap-2">
          <p className="text-xs font-medium text-white flex items-center gap-1.5">
            <KeyRound className="w-3.5 h-3.5" />{tx(" Connection password", " Bağlantı şifresi")}
          </p>
          {passwordSet && !editingPw && (
            <button
              type="button"
              onClick={() => setEditingPw(true)}
              className="text-[11px] text-slate-300 hover:text-white underline cursor-pointer"
            >
              {tx("Change password", "Şifreyi değiştir")}
            </button>
          )}
        </div>
        {passwordSet && !editingPw && (
          <p className="text-[11px] text-emerald-300 flex items-center gap-1.5">
            <Lock className="w-3.5 h-3.5" />{tx(" A password is set. Enter it on your phone to connect the phone.", " Şifre belirlenmiş. Bir telefonu bağlamak için bu şifreyi telefonda gir.")}
            {status?.hostFingerprint && (
              <span className="text-slate-400">
                {tx("Computer ID:", "Bilgisayar kimliği:")}{" "}
                <span className="font-mono text-white">{status.hostFingerprint}</span>
              </span>
            )}
          </p>
        )}
        {showPwForm && (
          <div className="space-y-2">
            <p className="text-[11px] text-slate-400">
              {passwordSet
                ? tx("Setting a new password removes the access of all paired phones.", "Yeni şifre belirleyince eşleşmiş tüm telefonların erişimi kalkar.")
                : tx("Set a password so your phone can control this PC. At least 8 characters; mixing letters, numbers and symbols is safer.", "Telefonun bu bilgisayarı kumanda edebilmesi için bir şifre belirle. En az 8 karakter; harf, rakam ve sembol karıştırmak daha güvenli.")}
            </p>
            <div className="flex flex-wrap items-center gap-2">
              <div className="relative">
                <input
                  type={showPw ? "text" : "password"}
                  value={pw}
                  onChange={(e) => setPw(e.target.value)}
                  placeholder={tx("New password", "Yeni şifre")}
                  autoComplete="new-password"
                  className="tk-input h-8 pl-2.5 pr-8 rounded-lg text-xs w-52"
                />
                <button
                  type="button"
                  onClick={() => setShowPw((s) => !s)}
                  title={showPw ? tx("Hide", "Gizle") : tx("Show", "Göster")}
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
                placeholder={tx("Password (again)", "Şifre (tekrar)")}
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
                {tx("Save", "Kaydet")}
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
                  {tx("Cancel", "Vazgeç")}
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
                {pw2 && pw !== pw2 && <span className="text-[11px] text-rose-300">{tx("· Passwords don't match", "· Şifreler aynı değil")}</span>}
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
          <p className="text-xs font-medium text-white">{tx("Turn on remote control", "Uzaktan kumandayı aç")}</p>
          <p className="text-[11px] text-slate-400">
            {passwordSet
              ? tx("While it is off, the PC opens no port to the network. The first time, Windows Firewall may ask for permission: allow only “Private networks”.", "Kapalıyken bilgisayar ağa hiçbir bağlantı noktası açmaz. İlk açılışta Windows Güvenlik Duvarı izin isteyebilir: yalnızca “Özel ağlar”a izin ver.")
              : tx("Set a connection password above first.", "Önce yukarıdan bir bağlantı şifresi belirle.")}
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
              {tx("Status", "Durum")}
            </p>
            {!status ? (
              <p className="text-xs text-slate-300 flex items-center gap-1.5">
                <Loader2 className="w-3.5 h-3.5 animate-spin" />{tx(" Checking...", " Kontrol ediliyor...")}
              </p>
            ) : status.running ? (
              <>
                <p className="text-sm font-semibold text-emerald-300">{tx("Waiting for a connection (encrypted)", "Bağlantı bekleniyor (şifreli)")}</p>
                <p className="text-[11px] text-slate-400">
                  {tx("Computer: ", "Bilgisayar: ")}<span className="text-white">{status.hostName}</span>
                </p>
                <p className="text-[11px] text-slate-400">
                  {tx("Address: ", "Adres: ")}<span className="font-mono text-white">{address ?? tx("no network found", "ağ bulunamadı")}</span>
                </p>
                {status.addresses.length > 1 && (
                  <p className="text-[10px] text-slate-500">
                    {tx("Other networks: ", "Diğer ağlar: ")}{status.addresses.slice(1).map((a) => `${a}:${status.port}`).join(", ")}
                  </p>
                )}
              </>
            ) : (
              <p className="text-sm font-semibold text-rose-300">{tx("Couldn't start", "Başlatılamadı")}</p>
            )}
            {status && status.lockedSeconds > 0 && (
              <p className="text-[11px] text-amber-300">
                {tx("Too many wrong passwords; pairing is locked for ", "Çok fazla yanlış şifre denendi; eşleşme ")}{status.lockedSeconds}{tx(" s.", " sn kilitli.")}
              </p>
            )}
            {status?.error && <p className="text-[11px] text-amber-300">{status.error}</p>}
          </div>

          <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-1.5">
            <p className="text-[11px] text-slate-400">{tx("Port", "Bağlantı noktası (port)")}</p>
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
              {tx("Default 47821. Automatic discovery uses the next port (", "Varsayılan 47821. Otomatik bulma bir sonraki portu (")}{(draft.remotePort || 47821) + 1}{tx("/UDP).", "/UDP) kullanır.")}
            </p>
          </div>

          <div className="p-3 rounded-xl bg-black/25 border border-white/[0.07] space-y-1.5 sm:col-span-2">
            <p className="text-[11px] text-slate-400">{tx("Paired devices", "Eşleşmiş cihazlar")}</p>
            {status && status.devices.length > 0 ? (
              <>
                <ul className="space-y-1">
                  {status.devices.map((d) => (
                    <li key={d.id} className="text-xs text-white flex items-center justify-between gap-2">
                      <span className="truncate">{d.name}</span>
                      <span className="flex items-center gap-2 shrink-0">
                        <span className="text-[10px] text-slate-500">
                          {d.lastSeen
                            ? tx(`last seen ${new Date(d.lastSeen).toLocaleTimeString(locale)}`, `son bağlantı ${new Date(d.lastSeen).toLocaleTimeString(locale)}`)
                            : tx(`paired ${new Date(d.pairedAt).toLocaleDateString(locale)}`, `eşleşme ${new Date(d.pairedAt).toLocaleDateString(locale)}`)}
                        </span>
                        <button
                          type="button"
                          title={tx("Remove this device's access", "Bu cihazın erişimini kaldır")}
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
                    onNotify("success", tx("Pairings Removed", "Eşleşmeler Kaldırıldı"), tx("Phones will have to connect with the password again.", "Telefonların yeniden şifreyle bağlanması gerekecek."));
                  }}
                  className="text-[11px] text-rose-300 hover:text-rose-200 flex items-center gap-1 cursor-pointer"
                >
                  <Trash2 className="w-3.5 h-3.5" />{tx(" Remove all pairings", " Tüm eşleşmeleri kaldır")}
                </button>
              </>
            ) : (
              <p className="text-xs text-slate-500">{tx("No paired phones yet.", "Henüz eşleşmiş bir telefon yok.")}</p>
            )}
          </div>
        </div>
      )}
    </section>
  );
};
