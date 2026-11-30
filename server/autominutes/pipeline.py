from pathlib import Path
import threading

from fastapi import HTTPException

from .turns import group_turns


class Cancelled(Exception):
    pass


class Engine:
    def __init__(self, store, providers):
        self.store, self.providers = store, providers
        self.wake = threading.Event()
        self.stop = threading.Event()
        self.thread = None
        self.execution_lock = threading.Lock()

    def start(self):
        self.thread = threading.Thread(target=self._loop, name="autominutes-processing", daemon=True)
        self.thread.start()

    def close(self):
        self.stop.set()
        self.wake.set()
        if self.thread:
            self.thread.join(timeout=5)

    def _loop(self):
        while not self.stop.is_set():
            self.run_pending()
            self.wake.wait(timeout=2)
            self.wake.clear()

    def run_pending(self):
        if not self.execution_lock.acquire(blocking=False):
            return
        try:
            while not self.stop.is_set():
                job = self.store.claim_job()
                if not job:
                    break
                self.run(job)
        finally:
            self.execution_lock.release()

    def run(self, job):
        def check():
            if self.stop.is_set() or self.store.job_cancelled(job):
                raise Cancelled()
        self.providers.cancel_check = check
        stage = "preparing"
        checkpoint = job["checkpoint"]
        provenance = getattr(self.providers, "provenance", lambda _: None)
        try:
            check()
            entry = self.store.get(job["entryId"])
            directory = self.store.entry_dir(entry["id"])
            if job["mode"] != "cleanup":
                if not checkpoint.get("pcm") or not Path(checkpoint["pcm"]).is_file():
                    self.store.checkpoint(job, "transcribing")
                    original, pcm = self.providers.prepare_audio(entry, directory)
                    checkpoint.update(original=str(original), pcm=str(pcm))
                    self.store.checkpoint(job, "transcribing")
                pcm = Path(checkpoint["pcm"])
                if not checkpoint.get("rawId"):
                    stage = "transcribing"
                    self.store.checkpoint(job, stage)
                    utterances = self.providers.transcribe(pcm)
                    if entry["kind"] == "memo":
                        utterances = group_turns(utterances, single_speaker=True)
                    check()
                    revision = self.store.add_model_revision(job, "raw", utterances, expected_raw=job["rawAtStart"], provenance=provenance(stage))
                    checkpoint["rawId"] = revision["id"]
                    self.store.checkpoint(job, stage)
                if entry["kind"] == "meeting" and not checkpoint.get("diarized"):
                    stage = "diarizing"
                    self.store.checkpoint(job, stage)
                    raw = self.store.revision(self.store.get(entry["id"]), checkpoint["rawId"], "raw")
                    utterances, speakers = self.providers.diarize(pcm, raw["utterances"])
                    utterances = group_turns(utterances)
                    check()
                    revision = self.store.add_model_revision(job, "raw", utterances, speakers=speakers, expected_raw=raw["id"], provenance=provenance(stage))
                    checkpoint.update(rawId=revision["id"], diarized=True)
                    self.store.checkpoint(job, stage)
            stage = "cleaning"
            self.store.checkpoint(job, stage)
            raw = self.store.revision(self.store.get(entry["id"]), checkpoint["rawId"], "raw")
            cleaned = checkpoint.setdefault("cleaned", {})
            for utterance in raw["utterances"]:
                check()
                if utterance["id"] not in cleaned:
                    text = self.providers.cleanup(utterance)
                    if not isinstance(text, str):
                        raise RuntimeError("Cleanup provider returned an invalid non-text result")
                    cleaned[utterance["id"]] = dict(utterance, text=text)
                    self.store.checkpoint(job, stage)
            check()
            if not checkpoint.get("cleanedRevisionId"):
                revision = self.store.add_model_revision(job, "cleaned", [cleaned[u["id"]] for u in raw["utterances"]], source_raw_id=raw["id"], provenance=provenance(stage))
                checkpoint["cleanedRevisionId"] = revision["id"]
                self.store.checkpoint(job, stage)
            self.store.finish(job, "done")
        except Cancelled:
            if self.stop.is_set() and not self.store.job_cancelled(job):
                # Persist running state; next process startup requeues it.
                return
            self.store.finish(job, "cancelled")
        except HTTPException as error:
            self.store.finish(job, "failed", {"stage": stage, "message": str(error.detail)[:2000]})
        except Exception as error:
            self.store.finish(job, "failed", {"stage": stage, "message": str(error)[:2000] or type(error).__name__})
        finally:
            self.providers.cancel_check = lambda: None
