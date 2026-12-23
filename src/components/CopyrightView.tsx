import React, { useEffect, useRef, useState } from "react";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { open as openDialog } from "@tauri-apps/plugin-dialog";
import {
  Ban,
  BadgeDollarSign,
  CheckCircle2,
  CircleHelp,
  Copy,
  ExternalLink,
  FileAudio,
  Info,
  Link2,
  Loader2,
  Music2,
  ShieldCheck,
  TriangleAlert,
} from "lucide-react";
import { api } from "../api";
import type { CopyrightLevel, CopyrightReport } from "../types";
import { MEDIA_EXTENSIONS, isLikelyUrl, matchesSearch, normalizeUrl } from "../utils";
import { tx } from "../i18n";

interface CopyrightViewProps {
  onNotify: (kind: "info" | "success" | "error", title: string, message: string) => void;
}

const LEVELS: Record<
  CopyrightLevel,
  { title: string; detail: string; color: string; icon: typeof Ban }
> = {
  allowed: {
    title: tx("You can use it", "Kullanabilirsin"),
    detail:
      tx("The owner allows use in videos. Follow the conditions (usually credit in the description), or you may still get a copyright claim.", "Hak sahibi videolarda kullanıma izin veriyor. Koşullarına uy (çoğunlukla açıklamada atıf); uymazsan yine telif talebi gelebilir."),
    color: "border-emerald-400/50 bg-emerald-500/10 text-emerald-300",
    icon: ShieldCheck,
  },
  allowed_non_commercial: {
    title: tx("You can use it, but you can't earn money", "Kullanabilirsin ama para kazanamazsın"),
    detail: tx("Only non-commercial use is allowed. Don't use it in a monetized video.", "İzin yalnızca ticari olmayan kullanım için. Para kazanılan videoda kullanma."),
    color: "border-sky-400/50 bg-sky-500/10 text-sky-300",
    icon: BadgeDollarSign,
  },
  claim: {
    title: tx("You will probably lose the ad money", "Para kazanma büyük olasılıkla kapanır"),
    detail:
      tx("The track is copyrighted. The video usually stays up and its earnings go to the owner, who can also block or remove it.", "Parça telifli. Genelde video yayında kalır, geliri hak sahibine gider. Hak sahibi isterse videoyu engelleyebilir veya kaldırtabilir."),
    color: "border-amber-400/50 bg-amber-500/10 text-amber-300",
    icon: BadgeDollarSign,
  },
  block: {
    title: tx("High copyright risk", "Telif riski yüksek"),
    detail: tx("The video may be blocked or your channel may get a copyright strike. Don't use it without permission.", "Video engellenebilir veya kanal telif ihlali uyarısı alabilir. İzin almadan kullanma."),
    color: "border-rose-400/50 bg-rose-500/10 text-rose-300",
    icon: Ban,
  },
  unknown: {
    title: tx("Nothing certain was found", "Kesin bilgi bulunamadı"),
    detail: tx("There is no proof that use is allowed. Treat it as copyrighted until you learn otherwise.", "İzin verildiğine dair kanıt yok. Aksini öğrenene kadar telifli say."),
    color: "border-slate-400/40 bg-slate-500/10 text-slate-300",
    icon: CircleHelp,
  },
};

const TONES = {
  good: <CheckCircle2 className="w-4 h-4 text-emerald-300 shrink-0 mt-0.5" />,
  bad: <TriangleAlert className="w-4 h-4 text-rose-300 shrink-0 mt-0.5" />,
  info: <Info className="w-4 h-4 text-cyan-300 shrink-0 mt-0.5" />,
};

export const CopyrightView: React.FC<CopyrightViewProps> = ({ onNotify }) => {
  const [fileName, setFileName] = useState("");
  const [busy, setBusy] = useState(false);
  const [dragging, setDragging] = useState(false);
  const [error, setError] = useState("");
  const [report, setReport] = useState<CopyrightReport | null>(null);

  const [link, setLink] = useState("");
  const busyRef = useRef(false);

  const analyze = async (input: string) => {
    if (busyRef.current) return;
    busyRef.current = true;
    setBusy(true);
    setError("");
    setReport(null);
    try {
      let source = input;
      if (isLikelyUrl(input)) {
        setFileName(input);
        const stream = await api.resolveStream(normalizeUrl(input), "audio");
        setFileName(stream.title);
        source = stream.proxyUrl;
      } else {
        setFileName(input.split(/[/\\]/).pop() || input);
      }
      setReport(await api.analyzeCopyright(source));
    } catch (err) {
      setError(String(err));
    } finally {
      busyRef.current = false;
      setBusy(false);
    }
  };

  // Tauri catches file drops itself; the HTML5 "drop" event doesn't give the file path.
  useEffect(() => {
    const unlisten = getCurrentWebview().onDragDropEvent(({ payload }) => {
      setDragging(payload.type === "enter" || payload.type === "over");
      if (payload.type === "drop" && payload.paths[0]) void analyze(payload.paths[0]);
    });
    return () => {
      void unlisten.then((off) => off());
    };
  }, []);

  const pickFile = async () => {
    const selected = await openDialog({
      multiple: false,
      title: tx("Choose the file to check for copyright", "Telifini kontrol etmek istediğin dosyayı seç"),
      filters: [{ name: tx("Audio & Video Files", "Ses & Video Dosyaları"), extensions: MEDIA_EXTENSIONS }],
    });
    if (typeof selected === "string") await analyze(selected);
  };

  const copyCredit = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text);
      onNotify("success", tx("Copied", "Kopyalandı"), tx("Paste the credit text into your video description.", "Atıf metnini video açıklamasına yapıştır."));
    } catch (err) {
      onNotify("error", tx("Couldn't Copy", "Kopyalanamadı"), String(err));
    }
  };

  const track = report?.track.matched ? report.track : null;
  const level = report && track ? LEVELS[report.level] : null;
  // Shazam sometimes matches little-known tracks to another record; a wrong "you can use it" is costly.
  const suspicious =
    track !== null &&
    report?.creditText &&
    !matchesSearch(track.title.split(/[([]/)[0], fileName) &&
    !track.artist.split(/[,&]/).some((name) => matchesSearch(name, fileName));

  return (
    <div className="max-w-4xl mx-auto space-y-6 pb-10">
      <button
        type="button"
        onClick={() => void pickFile()}
        disabled={busy}
        className={`tk-panel w-full rounded-2xl p-8 flex flex-col items-center text-center gap-3 outline-2 outline-dashed -outline-offset-8 focus-visible:outline-cyan-300 cursor-pointer disabled:cursor-wait transition-colors ${
          dragging ? "outline-cyan-300" : "outline-cyan-400/30 hover:outline-cyan-400/60"
        }`}
      >
        {busy ? (
          <Loader2 className="w-10 h-10 text-cyan-300 animate-spin" />
        ) : (
          <FileAudio className="w-10 h-10 text-cyan-300" />
        )}
        <span className="text-sm font-semibold text-white">
          {busy ? tx("Recognizing the track and checking copyright sources...", "Parça tanınıyor, telif kaynakları taranıyor...") : tx("Drop a file here or choose one", "Dosyayı buraya bırak veya seç")}
        </span>
        <span className="text-xs text-slate-400 break-all">
          {fileName || tx("The file name doesn't matter; the track is recognized by its sound.", "Dosya adı önemli değil; parça sesinden tanınır.")}
        </span>
      </button>

      <form
        onSubmit={(e) => {
          e.preventDefault();
          const url = link.trim();
          if (isLikelyUrl(url)) void analyze(url);
          else onNotify("info", tx("Invalid Link", "Geçersiz Bağlantı"), tx("Paste a valid video link.", "Geçerli bir video bağlantısı yapıştır."));
        }}
        className="flex gap-2.5"
      >
        <input
          type="text"
          value={link}
          onChange={(e) => setLink(e.target.value)}
          placeholder={tx("Or paste a video or music link", "Ya da video veya müzik bağlantısını yapıştır")}
          aria-label={tx("Video link", "Video bağlantısı")}
          className="tk-input flex-1 min-w-0 h-10 rounded-xl px-3 text-xs"
        />
        <button
          type="submit"
          disabled={busy || !link.trim()}
          className="tk-btn-primary h-10 px-4 rounded-xl text-xs flex items-center gap-1.5 cursor-pointer disabled:opacity-50 shrink-0"
        >
          <Link2 className="w-4 h-4" />
          <span>{tx("Check", "Kontrol Et")}</span>
        </button>
      </form>

      <div aria-live="polite" className="space-y-6">
        {error && (
          <div className="tk-panel rounded-2xl p-4 text-sm text-rose-300 border border-rose-400/40">
            {error}
          </div>
        )}

        {report && !track && (
          <div className="tk-panel rounded-2xl p-4 text-sm text-slate-300">
            {tx("Shazam didn't find this track. That doesn't mean it is copyright-free; don't use it unless you are sure of its source.", "Parça Shazam'da bulunamadı. Bu telifsiz olduğu anlamına gelmez; kaynağından emin değilsen kullanma.")}
          </div>
        )}

        {report && track && level && (
          <div className="tk-panel rounded-2xl p-5 space-y-5">
            <div className="flex gap-4 items-center">
              <div className="w-20 h-20 rounded-xl overflow-hidden bg-slate-900 border border-white/10 shrink-0 flex items-center justify-center">
                {track.coverArt ? (
                  <img src={track.coverArt} alt="" className="w-full h-full object-cover" />
                ) : (
                  <Music2 className="w-8 h-8 text-cyan-400" />
                )}
              </div>
              <div className="min-w-0">
                <h3 className="text-lg font-bold text-white truncate">{track.title}</h3>
                <p className="text-sm text-cyan-200 truncate">{track.artist}</p>
                <p className="text-[11px] text-slate-400 truncate">
                  {[track.label, track.releaseYear, track.genre].filter(Boolean).join(" · ")}
                </p>
              </div>
            </div>

            {suspicious && (
              <p className="flex gap-2.5 text-xs text-amber-200">
                <TriangleAlert className="w-4 h-4 shrink-0" />
                <span>
                  {tx("The file or video name doesn't look like the track that was found. Listen and make sure it is the right song before you use it in a video.", "Dosya veya video adı bulunan parçaya benzemiyor. Videoda kullanmadan önce dinleyip doğru şarkı olduğunu doğrula.")}{" "}
                  {track.shazamUrl && (
                    <a
                      href={track.shazamUrl}
                      target="_blank"
                      rel="noreferrer"
                      className="inline-flex items-center gap-1 text-cyan-300 hover:underline"
                    >
                      {tx("Open in Shazam ", "Shazam'da aç ")}<ExternalLink className="w-3 h-3" />
                    </a>
                  )}
                </span>
              </p>
            )}

            <div className={`rounded-xl border p-4 flex gap-3 ${level.color}`}>
              <level.icon className="w-6 h-6 shrink-0" />
              <div>
                <p className="text-base font-bold">{level.title}</p>
                <p className="text-xs text-slate-200 mt-1">{level.detail}</p>
              </div>
            </div>

            {report.evidence.length > 0 && (
              <ul className="space-y-2.5">
                {report.evidence.map((item, i) => (
                  <li key={i} className="flex gap-2.5 text-xs text-slate-200">
                    {TONES[item.tone]}
                    <span className="min-w-0 break-words">
                      {item.text}{" "}
                      {item.url && (
                        <a
                          href={item.url}
                          target="_blank"
                          rel="noreferrer"
                          className="inline-flex items-center gap-1 text-cyan-300 hover:underline"
                        >
                          {tx("Source ", "Kaynak ")}<ExternalLink className="w-3 h-3" />
                        </a>
                      )}
                    </span>
                  </li>
                ))}
              </ul>
            )}

            {report.creditText && (
              <div className="rounded-xl bg-black/30 border border-white/10 p-3 flex items-start gap-3">
                <pre className="flex-1 min-w-0 whitespace-pre-wrap break-all text-xs text-slate-200 font-sans">
                  {report.creditText}
                </pre>
                <button
                  type="button"
                  onClick={() => void copyCredit(report.creditText!)}
                  className="tk-btn-ghost h-8 px-3 rounded-lg text-xs flex items-center gap-1.5 cursor-pointer shrink-0"
                >
                  <Copy className="w-3.5 h-3.5" />
                  <span>{tx("Copy Credit", "Atfı Kopyala")}</span>
                </button>
              </div>
            )}
          </div>
        )}
      </div>

      <p className="text-[11px] text-slate-400 text-center">
        {tx("This is an estimate, not legal advice. YouTube doesn't publish its copyright rules for everyone. For a sure answer, upload the video as \"Unlisted\" first and look at the copyright check in YouTube Studio.", "Bu bir tahmindir, hukuki görüş değildir. YouTube telif kurallarını herkese açmaz. Kesin sonuç için videoyu önce \"Liste dışı\" yükleyip YouTube Studio'daki telif kontrolüne bak.")}
      </p>
    </div>
  );
};
