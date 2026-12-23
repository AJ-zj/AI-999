import json
import os
import re
from contextlib import asynccontextmanager
from typing import Any, Dict, List, Optional

from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException
from fastapi.middleware.cors import CORSMiddleware
from openai import OpenAI
from pydantic import BaseModel, Field

from database import (
    add_chat_log,
    get_contact,
    get_recent_chat_logs,
    init_db,
    list_contacts,
    upsert_contact,
)

load_dotenv()

LLM_BASE_URL = os.getenv("LLM_BASE_URL", "https://api.deepseek.com/v1")
LLM_API_KEY = os.getenv("LLM_API_KEY", "")
LLM_MODEL = os.getenv("LLM_MODEL", "deepseek-chat")
PORT = int(os.getenv("PORT", "8000"))


@asynccontextmanager
async def lifespan(_: FastAPI):
    init_db()
    yield


app = FastAPI(title="AI 聊天辅助输入法后端", version="1.0.0", lifespan=lifespan)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)


class ContactUpsertRequest(BaseModel):
    id: Optional[int] = Field(default=None, description="联系人ID，传入则更新，不传则新增")
    name: str = Field(..., min_length=1, max_length=50, description="联系人昵称")
    relationship: str = Field(default="", max_length=50, description="关系标签，如老板/朋友/暧昧对象/甲方")
    style_notes: str = Field(default="", max_length=300, description="沟通注意事项")


class SuggestRequest(BaseModel):
    contact_id: int = Field(..., description="联系人ID")
    incoming_text: str = Field(..., min_length=1, description="对方发过来的消息内容")
    intent: Optional[str] = Field(default="默认", description="回复意图，如默认/幽默/委婉拒绝/简短")


class SuggestResponse(BaseModel):
    r1: str
    r2: str
    r3: str


class FeedbackRequest(BaseModel):
    contact_id: int = Field(..., description="联系人ID")
    incoming_text: str = Field(..., min_length=1, description="对方发过来的消息内容")
    chosen_reply: str = Field(..., min_length=1, description="用户最终点击上屏的回复")


def _get_llm_client() -> OpenAI:
    if not LLM_API_KEY or LLM_API_KEY == "your_api_key_here":
        raise HTTPException(
            status_code=500,
            detail="尚未配置有效的 LLM_API_KEY，请在 backend/.env 中填写后重启服务。",
        )
    return OpenAI(base_url=LLM_BASE_URL, api_key=LLM_API_KEY)


def _build_system_prompt(contact: Dict[str, Any], history: List[Dict[str, Any]], intent: str) -> str:
    history_block = "暂无历史记录，请依据人物关系给出最自然的真人日常口吻。"
    if history:
        lines = []
        for idx, item in enumerate(history, start=1):
            lines.append(
                f"{idx}. 对方：「{item['incoming_text']}」 -> 我回：「{item['chosen_reply']}」"
            )
        history_block = "\n".join(lines)

    return f"""你是一个替用户在微信/聊天软件里写日常回复的真人嘴替，不要让对方看出任何 AI 痕迹。

【当前聊天对象档案】
- 昵称：{contact['name']}
- 与我的关系：{contact['relationship'] or '普通联系人'}
- 沟通注意事项：{contact['style_notes'] or '无特殊要求'}

【我最近和该对象真实选用过的历史回复（Few-shot 说话风格样本）】
{history_block}

【本次回复意图】
{intent or '默认'}

【铁律要求】
1. 严禁客服腔（绝对不能出现“好的亲”“没问题的”“非常感谢您的理解”“如果有任何需要请随时告诉我”等话术）。
2. 严禁油腻、说教、书面语或翻译腔，必须像真人在手机上随手敲出来的口语。
3. 每条回复尽量简短有力，严格控制在 30 个汉字以内（标点可少用甚至不用，符合真实聊天习惯）。
4. 充分模仿【历史回复】里用户的用词习惯、语气长度和标点风格。
5. 严格只输出一个合法 JSON 对象，格式固定为：
{{"r1": "第一条回复", "r2": "第二条回复", "r3": "第三条回复"}}
不要输出任何 Markdown 代码块标记或多余解释。"""


def _parse_suggestions(raw_text: str) -> SuggestResponse:
    cleaned = raw_text.strip()
    # 兼容模型可能包裹 ```json ... ``` 的情况
    fence_match = re.search(r"```(?:json)?\s*(\{.*?\})\s*```", cleaned, re.DOTALL)
    if fence_match:
        cleaned = fence_match.group(1)

    try:
        data = json.loads(cleaned)
    except json.JSONDecodeError:
        json_match = re.search(r"\{.*\}", cleaned, re.DOTALL)
        if not json_match:
            raise HTTPException(status_code=502, detail=f"模型返回格式非 JSON: {raw_text[:200]}")
        try:
            data = json.loads(json_match.group(0))
        except json.JSONDecodeError as exc:
            raise HTTPException(status_code=502, detail=f"解析模型 JSON 失败: {exc}") from exc

    r1 = str(data.get("r1", "")).strip()
    r2 = str(data.get("r2", "")).strip()
    r3 = str(data.get("r3", "")).strip()
    if not (r1 and r2 and r3):
        raise HTTPException(status_code=502, detail="模型返回的 r1/r2/r3 字段不完整")
    return SuggestResponse(r1=r1, r2=r2, r3=r3)


@app.get("/health")
def health_check() -> Dict[str, str]:
    return {"status": "ok"}


@app.get("/api/contacts")
def api_list_contacts() -> List[Dict[str, Any]]:
    return list_contacts()


@app.post("/api/contacts")
def api_upsert_contact(payload: ContactUpsertRequest) -> Dict[str, Any]:
    return upsert_contact(
        name=payload.name,
        relationship=payload.relationship,
        style_notes=payload.style_notes,
        contact_id=payload.id,
    )


@app.post("/api/suggest", response_model=SuggestResponse)
def api_suggest(payload: SuggestRequest) -> SuggestResponse:
    contact = get_contact(payload.contact_id)
    if not contact:
        raise HTTPException(status_code=404, detail=f"联系人 ID={payload.contact_id} 不存在")

    history = get_recent_chat_logs(payload.contact_id, limit=10)
    system_prompt = _build_system_prompt(contact, history, payload.intent or "默认")
    client = _get_llm_client()

    user_content = f"对方刚发来：{payload.incoming_text.strip()}\n请给我 3 条可直接发送的回复。"

    try:
        completion = client.chat.completions.create(
            model=LLM_MODEL,
            messages=[
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_content},
            ],
            temperature=0.8,
            response_format={"type": "json_object"},
        )
    except Exception as exc:
        # 若部分兼容服务不支持 response_format，回退一次普通调用
        if "response_format" in str(exc).lower():
            completion = client.chat.completions.create(
                model=LLM_MODEL,
                messages=[
                    {"role": "system", "content": system_prompt},
                    {"role": "user", "content": user_content},
                ],
                temperature=0.8,
            )
        else:
            raise HTTPException(status_code=502, detail=f"调用大模型接口失败: {exc}") from exc

    raw_content = completion.choices[0].message.content or ""
    return _parse_suggestions(raw_content)


@app.post("/api/feedback")
def api_feedback(payload: FeedbackRequest) -> Dict[str, Any]:
    contact = get_contact(payload.contact_id)
    if not contact:
        raise HTTPException(status_code=404, detail=f"联系人 ID={payload.contact_id} 不存在")
    record = add_chat_log(
        contact_id=payload.contact_id,
        incoming_text=payload.incoming_text.strip(),
        chosen_reply=payload.chosen_reply.strip(),
    )
    return {"status": "saved", "record": record}


if __name__ == "__main__":
    import uvicorn

    uvicorn.run("main:app", host="0.0.0.0", port=PORT, reload=False)
