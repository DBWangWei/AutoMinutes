from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator

MAX_AUDIO_BYTES = 512 * 1024 * 1024
MAX_PART_BYTES = 64 * 1024 * 1024
MAX_DURATION_MS = 2 * 60 * 60 * 1000 + 3000

AudioExtension = Literal["m4a", "mp4", "mp3", "wav", "ogg", "flac", "aac", "webm", "3gp", "amr", "mka", "m4b"]
AUDIO_MIME = {
    "m4a": "audio/mp4", "mp4": "audio/mp4", "mp3": "audio/mpeg", "wav": "audio/wav",
    "ogg": "audio/ogg", "flac": "audio/flac", "aac": "audio/aac", "webm": "audio/webm",
    "3gp": "audio/3gpp", "amr": "audio/amr", "mka": "audio/x-matroska", "m4b": "audio/mp4",
}


class Model(BaseModel):
    model_config = ConfigDict(extra="forbid")


class Part(Model):
    index: int = Field(ge=0, le=1999)
    sizeBytes: int = Field(gt=0, le=MAX_PART_BYTES)
    sha256: str = Field(pattern=r"^[0-9a-f]{64}$")


class EntryInput(Model):
    id: UUID
    title: str = Field(min_length=1, max_length=300)
    kind: Literal["memo", "meeting"]
    createdAt: datetime
    durationMs: int = Field(gt=0, le=MAX_DURATION_MS)
    parts: list[Part] = Field(min_length=1, max_length=2000)

    @field_validator("createdAt")
    @classmethod
    def timezone_required(cls, value):
        if value.tzinfo is None:
            raise ValueError("createdAt must include a timezone")
        return value

    @model_validator(mode="after")
    def ordered_parts(self):
        if [p.index for p in self.parts] != list(range(len(self.parts))):
            raise ValueError("parts must use contiguous indices starting at zero")
        if sum(p.sizeBytes for p in self.parts) > MAX_AUDIO_BYTES:
            raise ValueError("recording exceeds 512 MiB")
        return self


class Utterance(Model):
    id: str = Field(pattern=r"^[A-Za-z0-9_-]{1,100}$")
    startMs: int = Field(ge=0, le=MAX_DURATION_MS)
    endMs: int = Field(ge=0, le=MAX_DURATION_MS)
    speakerId: str | None = Field(default=None, pattern=r"^[A-Za-z0-9_-]{1,100}$")
    text: str = Field(max_length=100000)

    @model_validator(mode="after")
    def interval(self):
        if self.endMs < self.startMs:
            raise ValueError("endMs precedes startMs")
        return self


class RevisionInput(Model):
    id: UUID
    kind: Literal["raw", "cleaned"]
    baseRevisionId: UUID
    sourceRawId: UUID | None = None
    origin: Literal["edit", "restore"] = "edit"
    utterances: list[Utterance] = Field(min_length=1, max_length=50000)

    @model_validator(mode="after")
    def unique_utterances(self):
        if len({u.id for u in self.utterances}) != len(self.utterances):
            raise ValueError("utterance IDs must be unique")
        return self


class PairInput(Model):
    code: str = Field(min_length=1, max_length=200)
    deviceName: str = Field(min_length=1, max_length=100)


class JobCommandInput(Model):
    requestId: UUID | None = None


class CleanupInput(JobCommandInput):
    rawRevisionId: UUID


class SpeakerInput(Model):
    requestId: UUID
    operation: Literal["rename", "merge", "split", "reassign"]
    speakerId: str | None = Field(default=None, pattern=r"^[A-Za-z0-9_-]{1,100}$")
    targetId: str | None = Field(default=None, pattern=r"^[A-Za-z0-9_-]{1,100}$")
    name: str | None = Field(default=None, min_length=1, max_length=100)
    newName: str | None = Field(default=None, min_length=1, max_length=100)
    utteranceIds: list[str] = Field(default_factory=list, max_length=50000)
    baseRawId: UUID | None = None

    @model_validator(mode="after")
    def required_fields(self):
        if self.operation == "rename" and (not self.speakerId or not self.name):
            raise ValueError("rename requires speakerId and name")
        if self.operation != "rename" and self.baseRawId is None:
            raise ValueError("attribution changes require baseRawId")
        if self.operation == "merge" and (not self.speakerId or not self.targetId or self.speakerId == self.targetId):
            raise ValueError("merge requires different speakerId and targetId")
        if self.operation == "split" and (not self.speakerId or not self.utteranceIds or not self.newName):
            raise ValueError("split requires speakerId, utteranceIds and newName")
        if self.operation == "reassign" and (not self.targetId or not self.utteranceIds):
            raise ValueError("reassign requires targetId and utteranceIds")
        return self
