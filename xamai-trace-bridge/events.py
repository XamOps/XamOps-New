"""The event xamops-service sends for each XamAI answer. Bounded, so a bad sender cannot flood memory."""
from typing import Optional

from pydantic import BaseModel, Field

MAX_TEXT = 20_000


class Step(BaseModel):
    tool: str = Field(max_length=100)
    arguments: str = Field(default='{}', max_length=4_000)
    # Only present when xamops-service was told to share content.
    result: Optional[str] = Field(default=None, max_length=MAX_TEXT)
    withheld: bool = False


class Event(BaseModel):
    kind: str = Field(default='chat', pattern='^[a-z][a-z_]{0,19}$')
    reference: Optional[str] = Field(default=None, max_length=200)
    clientId: Optional[int] = None
    accountId: Optional[str] = Field(default=None, max_length=100)
    question: Optional[str] = Field(default=None, max_length=MAX_TEXT)
    answer: Optional[str] = Field(default=None, max_length=MAX_TEXT)
    blocked: bool = False
    stoppedEarly: bool = False
    failed: bool = False
    protection: Optional[str] = Field(default=None, max_length=100)
    runtime: Optional[str] = Field(default=None, max_length=200)
    modelCalls: int = Field(default=0, ge=0, le=1_000)
    inputTokens: int = Field(default=0, ge=0)
    outputTokens: int = Field(default=0, ge=0)
    latencyMs: int = Field(default=0, ge=0)
    responseIds: list[str] = Field(default_factory=list, max_length=50)
    steps: list[Step] = Field(default_factory=list, max_length=50)
