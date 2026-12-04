"""A small local language model that answers one closed question about a meeting.

Optional: needs the `llm` extra (llama-cpp-python). The model file is downloaded once into
the model cache, like the speech models, and then runs offline on the CPU.
"""

import importlib.util
import json

from . import models

# Qwen2.5 1.5B instruct, 4-bit: about 1.1 GB, reads Russian well enough for this task.
MODEL = "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_K_M.gguf"
STATUSES = ("agreed", "changed", "cancelled", "no")
SCHEMA = {
    "type": "object",
    "properties": {"status": {"enum": list(STATUSES)}, "title": {"type": "string", "maxLength": 60}},
    "required": ["status", "title"],
}


def available() -> bool:
    return importlib.util.find_spec("llama_cpp") is not None


def asker(threads: int):
    """A function prompt -> {"status", "title"}; loads the model on the first call only."""
    model = None

    def ask(prompt: str) -> dict:
        nonlocal model
        if model is None:
            from llama_cpp import Llama

            model = Llama(model_path=str(models.fetch(MODEL)), n_ctx=2048, n_threads=threads, verbose=False)
        reply = model.create_chat_completion(
            messages=[{"role": "system", "content": "Ты разбираешь расшифровку рабочего разговора. Отвечай только JSON."},
                      {"role": "user", "content": prompt}],
            response_format={"type": "json_object", "schema": SCHEMA}, temperature=0, max_tokens=80)
        return json.loads(reply["choices"][0]["message"]["content"])

    return ask
