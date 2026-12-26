"""FastAPI 路由。僅供本機使用（uvicorn 綁 127.0.0.1）。"""

from __future__ import annotations

import asyncio
import contextlib
import datetime
import json
import sqlite3
import sys
import uuid
from pathlib import Path

from dotenv import load_dotenv

# 專案根目錄的 .env（git 忽略），放 API key 與檔次覆寫。必須在 import models
# 之前載入：資料落點（TREESAY_DATA_DIR）在 import 時就決定。只在直接執行時
# 載入——測試 import main 時不該吃到本機的 key 與設定。shell 已 export 的
# 同名變數優先，.env 不覆蓋。
ENV_FILE = Path(__file__).resolve().parent.parent / ".env"
if __name__ == "__main__":
    load_dotenv(ENV_FILE)

from fastapi import Depends, FastAPI, File, Form, HTTPException, Response, UploadFile  # noqa: E402
from fastapi.staticfiles import StaticFiles  # noqa: E402
from pydantic import BaseModel, ValidationError  # noqa: E402
from sqlalchemy import delete, select  # noqa: E402
from sqlalchemy.dialects.sqlite import insert as sqlite_insert  # noqa: E402
from sqlalchemy.orm import selectinload  # noqa: E402
from starlette.exceptions import HTTPException as StarletteHTTPException  # noqa: E402

import ai  # noqa: E402
import models  # noqa: E402
import prompts  # noqa: E402
import questions  # noqa: E402
from models import ApiUsage, Day, ForgottenMemory, Memory, Message, WeeklyReport  # noqa: E402

FRONTEND_DIST = Path(__file__).resolve().parent.parent / "frontend" / "dist"

TREE_ASLEEP = "樹睡著了，等等再來 🌙"
KEY_MISSING = (
    f"樹還沒連上森林 🌱 請在專案根目錄的 .env 填入 {ai.API_KEY_ENV}，再重新啟動樹說。"
)
KEY_INVALID = (
    f"樹在等你開門 🌿 這把 API key 打不開門，請確認 {ai.API_KEY_ENV} 是否正確。"
)
UNREACHABLE = "連不上森林，等網路順一點再試一次 🌙"
OUT_OF_CREDIT = "樹的養分用完了 🍂 到 Claude Console 補一點額度，或把花費上限調高，樹就會醒來"
MODEL_UNAVAILABLE = (
    "這把 key 的帳號還用不了這個模型 🌿 在 .env 用 TREESAY_PLANT_MODEL、TREESAY_WEEKLY_MODEL"
    " 換一個，再重新啟動樹說。"
)
PLANTING_STALE_SECONDS = 300

# 今天之外還能回頭補種的天數。窗口刻意留短：如果任何一天都補得回來，森林就從
# 「發生過的紀錄」變成可以填滿的成果，空格會變成待辦事項——那正是這個 App 最
# 想避開的東西。而且它必須短於一週，否則會出現「週報早就生成快取、之後才補種
# 那天」的不一致（週報只生成已結束的週且永久快取）。
BACKFILL_WINDOW_DAYS = 2
BACKFILL_EXPIRED = "這一天已經走遠了，就讓它安靜地留著吧 🍂"

# 樹的記憶：種樹一次最多記下幾件事／注入 prompt 的條數上限／週報整理後的保留上限。
# 上限存在的理由不是省 token，是防走樣——記憶清單一旦長到讀不完，
# 「樹記得你」就退化成「樹存了一堆你的資料」。
PLANT_MEMORY_LIMIT = 3
MEMORY_PROMPT_LIMIT = 20
MEMORY_KEEP_LIMIT = 30

# 種一次樹最多留幾個關鍵詞。它是回望的線索，不是分類系統。
PLANT_KEYWORD_LIMIT = 4

# 近期日記注入：只取目標日往前這幾天內、最多這幾篇。窗口刻意小——
# 「近期」要對得起這兩個字，一個月前的日記突然被翻出來不是連續性，是驚嚇。
RECENT_DIARY_DAYS = 7
RECENT_DIARY_LIMIT = 3
RECENT_DIARY_CHARS = 300


def ai_http_error(exc: ai.AIError) -> HTTPException:
    """把 AI 失敗轉成使用者能行動的訊息。

    環境沒設好時重按幾次也不會好，要講清楚該修什麼；其餘失敗維持
    療癒文案，不裸露技術錯誤（真正的原因記在後端 log）。
    """
    if isinstance(exc, ai.AIKeyMissingError):
        return HTTPException(503, KEY_MISSING)
    if isinstance(exc, ai.AIKeyInvalidError):
        return HTTPException(503, KEY_INVALID)
    if isinstance(exc, ai.AIOutOfCreditError):
        return HTTPException(503, OUT_OF_CREDIT)
    if isinstance(exc, ai.AIModelUnavailableError):
        return HTTPException(503, MODEL_UNAVAILABLE)
    if isinstance(exc, ai.AIUnreachableError):
        return HTTPException(502, UNREACHABLE)
    return HTTPException(502, TREE_ASLEEP)

models.init_db()


def check_environment() -> None:
    """啟動時檢查 API key 有沒有設，沒有就在終端機講清楚。

    不中止啟動——森林、日記詳情這些讀取功能不需要 AI，環境沒設好
    也還能回來看已經種下的樹。
    """
    try:
        ai.check_key()
    except ai.AIKeyMissingError:
        print(
            f"\n⚠️  沒有設定 {ai.API_KEY_ENV}。請到 Claude Console 取得 API key，填進：\n"
            f"   {ENV_FILE}\n"
            "   （沒有這個檔案就從 .env.example 複製一份）\n"
            "   種樹與週報會失敗，其餘功能正常。\n",
            file=sys.stderr,
        )


def show_ai_profiles() -> None:
    """印出實際生效的模型檔次——調了環境變數卻沒吃到，是查不出來的那種問題。

    順便提醒不在價目表上的模型：那些呼叫會記成未計價，費用頁會少算。
    """
    print(f"🌳 AI 檔次：{ai.profile_summary()}", file=sys.stderr)
    unpriced = ai.unpriced_models()
    if unpriced:
        print(
            f"⚠️  {'、'.join(unpriced)} 不在 ai.PRICES 價目表裡，這些呼叫的費用算不出來，\n"
            "   「AI 費用」頁會少算。到 backend/ai.py 的 PRICES 補上那個模型的價格即可。",
            file=sys.stderr,
        )


class SPAStaticFiles(StaticFiles):
    """前端走 history mode，/forest 這類路徑沒有對應檔案，一律回 index.html。"""

    async def get_response(self, path: str, scope):
        try:
            response = await super().get_response(path, scope)
        except StarletteHTTPException as exc:
            # assets/ 找不到就是找不到：回 HTML 給要 JS 的瀏覽器，只會壞得更難懂
            if exc.status_code != 404 or path.startswith("assets"):
                raise
            response = await super().get_response("index.html", scope)
        # 頁面每次都跟這裡確認有沒有新版：不說的話瀏覽器會自己猜能放多久，
        # 更新重新打包之後，可能好幾天看到的還是舊畫面。assets/ 檔名帶雜湊，不必確認
        if not path.startswith("assets"):
            response.headers["Cache-Control"] = "no-cache"
        return response


def check_frontend() -> None:
    """沒有 build 產物時提醒，但不影響 vite dev server 的開發流程。"""
    if not FRONTEND_DIST.is_dir():
        print(
            "\nℹ️  找不到 frontend/dist，此位址只提供 API。\n"
            "   要單一位址啟動請先在 frontend/ 執行：npm install && npm run build\n"
            "   （開發時用 vite dev server 則可忽略）\n",
            file=sys.stderr,
        )


def release_interrupted_planting() -> None:
    """放開上次種到一半、後端就被關掉的那天。

    樹只在這個程序裡種，程序剛啟動就還鎖著的，一定沒有人在種。不放開的話，
    那天寫不了字，過了凌晨 4:00 更是永遠補不了種。
    """
    with models.SessionLocal() as db:
        for day in db.scalars(select(Day).where(Day.status == "planting")):
            day.status = "collecting"
            day.planting_started_at = None
        db.commit()


@contextlib.asynccontextmanager
async def lifespan(app: FastAPI):
    release_interrupted_planting()
    check_environment()
    show_ai_profiles()
    check_frontend()
    yield


app = FastAPI(title="樹說 TreeSay", lifespan=lifespan)
app.mount("/photos", StaticFiles(directory=models.PHOTOS_DIR), name="photos")


def get_db():
    db = models.SessionLocal()
    try:
        yield db
    finally:
        db.close()


def get_or_create_day(db, date: datetime.date) -> Day:
    day = db.scalar(select(Day).where(Day.date == date))
    if day is None:
        # question 在這一列誕生時就蓋章存下（見 models.Day.question 的說明）
        # 兩則話同時進來會同時想建這一天，date 是唯一的：後到的那個安靜讓開，用先建好的
        db.execute(
            sqlite_insert(Day)
            .values(date=date, status="collecting", question=questions.question_for(date))
            .on_conflict_do_nothing(index_elements=[Day.date])
        )
        day = db.scalars(select(Day).where(Day.date == date)).one()
    return day


def is_photo(photo: UploadFile) -> bool:
    # 瀏覽器不一定認得 HEIC，型別會是空的或 octet-stream，那時看副檔名
    return (photo.content_type or "").startswith("image/") or Path(
        photo.filename or ""
    ).suffix.lower() in (".heic", ".heif")


def photo_file(path: str) -> Path | None:
    """訊息裡的照片在磁碟上的位置；跑出 photos 資料夾的（匯入檔寫的）不認。"""
    root = models.PHOTOS_DIR.resolve()
    file = (root / path).resolve()
    return file if file.is_relative_to(root) and file != root else None


def message_dict(m: Message) -> dict:
    return {
        "id": m.id,
        "content": m.content,
        "photo_url": f"/photos/{m.photo_path}" if m.photo_path else None,
        "created_at": m.created_at.isoformat(),
    }


def can_plant_day(day: Day | None, date: datetime.date, today: datetime.date) -> bool:
    """那一天現在還能不能種樹——今天隨時可以，過去的只在補種窗口內可以。"""
    if day is None or day.status != "collecting" or not day.messages:
        return False
    return 0 <= (today - date).days <= BACKFILL_WINDOW_DAYS


def backfill_candidate(db, today: datetime.date) -> str | None:
    """窗口內留了話卻沒收尾、最早的那一天——首頁遞補種邀請用。

    一次只遞一天：多天並列就成了待辦清單。挑最早的，因為它最先過期，
    種下之後下一天自然浮上來。沒有這樣的天就回 None，首頁那行字整個不出現。
    """
    days = db.scalars(
        select(Day)
        .where(
            Day.date >= today - datetime.timedelta(days=BACKFILL_WINDOW_DAYS),
            Day.date < today,
            Day.status == "collecting",
        )
        .options(selectinload(Day.messages))
        .order_by(Day.date)
    ).all()
    for d in days:
        if d.messages:
            return d.date.isoformat()
    return None


def day_keywords(day: Day) -> list[str]:
    # 落盤之前種的樹沒有關鍵詞（NULL），當空清單——不回頭重跑 AI
    return json.loads(day.keywords_json) if day.keywords_json else []


def day_dict(day: Day | None, date: datetime.date) -> dict:
    today = models.effective_date(models.now_local())
    if day is None:
        return {
            "date": date.isoformat(),
            "status": "collecting",
            # 這一天還沒有任何記錄（連 row 都沒有），問題現算現看即可；
            # 第一則訊息進來、row 誕生時才蓋章成事實
            "question": questions.question_for(date),
            "diary": None,
            "emotion": None,
            "tree_reply": None,
            "keywords": [],
            "planted_at": None,
            "messages": [],
            "can_plant": False,
        }
    return {
        "date": day.date.isoformat(),
        "status": day.status,
        "question": day.question or questions.question_for(date),
        "diary": day.diary_text,
        "emotion": day.emotion,
        "tree_reply": day.tree_reply,
        "keywords": day_keywords(day),
        "planted_at": day.planted_at.isoformat() if day.planted_at else None,
        "messages": [message_dict(m) for m in day.messages],
        "can_plant": can_plant_day(day, date, today),
    }


# ---------- 今日 ----------


@app.get("/api/today")
def get_today(db=Depends(get_db)):
    date = models.effective_date(models.now_local())
    day = db.scalar(select(Day).where(Day.date == date))
    payload = day_dict(day, date)
    payload["backfill_candidate"] = backfill_candidate(db, date)
    return payload


@app.post("/api/messages", status_code=201)
def create_message(
    content: str = Form(""),
    photo: UploadFile | None = File(None),
    db=Depends(get_db),
):
    # 瀏覽器用表單送出時會把換行變成 CRLF，存成跟修改（JSON）一樣的 LF
    content = content.replace("\r\n", "\n").strip()
    if photo is not None and not photo.filename:
        photo = None
    if not content and photo is None:
        raise HTTPException(400, "想說什麼都可以，但訊息是空的喔")
    if photo is not None and not is_photo(photo):
        raise HTTPException(400, "這個檔案樹看不懂 🍂 換一張照片試試")
    now = models.now_local()
    date = models.effective_date(now)
    day = get_or_create_day(db, date)
    if day.status == "planted":
        raise HTTPException(409, "今天的樹已經種下了，新的想法留到明天吧 🌱")
    if day.status == "planting":
        raise HTTPException(409, "樹正在生長中，等它一下 🌱")

    photo_path = None
    if photo is not None:
        day_dir = models.PHOTOS_DIR / date.isoformat()
        day_dir.mkdir(parents=True, exist_ok=True)
        suffix = Path(photo.filename).suffix.lower() or ".jpg"
        filename = f"{uuid.uuid4().hex}{suffix}"
        (day_dir / filename).write_bytes(photo.file.read())
        photo_path = f"{date.isoformat()}/{filename}"

    msg = Message(day_id=day.id, content=content, photo_path=photo_path, created_at=now)
    db.add(msg)
    db.commit()
    return message_dict(msg)


def editable_message(db, message_id: int, action: str) -> Message:
    """取出一則還能改動的訊息：樹還沒收下的話才可以再整理。

    收回與修改共用同一條界線——種下之後日記就是從這些話長出來的，
    事後改素材會讓日記對不上，錯字也是那天的一部分。
    """
    msg = db.get(Message, message_id)
    if msg is None:
        raise HTTPException(404, "找不到這則訊息")
    today = models.effective_date(models.now_local())
    if msg.day.date != today or msg.day.status != "collecting":
        raise HTTPException(409, f"只有今天還沒種樹前的訊息可以{action}")
    return msg


class MessageUpdate(BaseModel):
    content: str


@app.patch("/api/messages/{message_id}")
def update_message(message_id: int, payload: MessageUpdate, db=Depends(get_db)):
    """改一則說錯的話。只動文字，照片要換請收回重傳。

    不記錄改過的痕跡（沒有 edited_at、沒有「已編輯」標記）：這是自己的
    日記，沒有另一個人需要知道你改了什麼。時間留在說出口的那一刻。
    """
    msg = editable_message(db, message_id, "修改")
    content = payload.content.strip()
    if not content and msg.photo_path is None:
        raise HTTPException(400, "整句不想留的話，用收回就好")
    msg.content = content
    db.commit()
    return message_dict(msg)


@app.delete("/api/messages/{message_id}")
def delete_message(message_id: int, db=Depends(get_db)):
    msg = editable_message(db, message_id, "收回")
    if msg.photo_path and (file := photo_file(msg.photo_path)):
        file.unlink(missing_ok=True)
    db.delete(msg)
    db.commit()
    return {"ok": True}


async def plant_day(db, date: datetime.date, now: datetime.datetime) -> dict:
    """種下某一天的樹。date 是今天就是正常結算，是過去某天就是補種。"""
    days_ago = (models.effective_date(now) - date).days
    if days_ago < 0:
        raise HTTPException(400, "那一天還沒到呢")
    if days_ago > BACKFILL_WINDOW_DAYS:
        raise HTTPException(409, BACKFILL_EXPIRED)
    day = db.scalar(select(Day).where(Day.date == date))
    if day is None or not day.messages:
        raise HTTPException(
            400, "今天還沒有想法丟給樹" if days_ago == 0 else "這一天沒有留下什麼話"
        )
    if day.status == "planted":
        raise HTTPException(
            409, "今天的樹已經種下了 🌳" if days_ago == 0 else "這一天的樹已經種下了 🌳"
        )
    if day.status == "planting":
        started = day.planting_started_at
        if started and (now - started).total_seconds() < PLANTING_STALE_SECONDS:
            raise HTTPException(409, "樹正在生長中 🌱")

    day.status = "planting"
    day.planting_started_at = now
    db.commit()
    try:
        return await grow_tree(db, day, days_ago)
    except BaseException as e:
        # 什麼原因失敗都要放開（連請求被取消也是），不然那天會一直鎖著。
        # 但只放開自己這次的：等太久、另一次已經接手甚至種好了的話，不能把它退回去
        db.rollback()
        db.refresh(day)
        if day.status == "planting" and day.planting_started_at == now:
            day.status = "collecting"
            day.planting_started_at = None
            db.commit()
        if isinstance(e, ai.AIError):
            raise ai_http_error(e)
        raise


async def grow_tree(db, day: Day, days_ago: int) -> dict:
    """把那天的話交給 AI，長成日記存起來。失敗就往外丟，由 plant_day 放開那天。"""
    date = day.date
    # 照片直接附進請求，prompt 裡只用編號指涉——本機路徑不必讓 AI 知道。
    # 送不出去的照片（格式不支援、太大）只標記樹看不到，種樹照常。
    # 解碼與縮圖是 CPU 工作，丟到執行緒做，不卡住 event loop。
    photo_paths = [models.PHOTOS_DIR / m.photo_path for m in day.messages if m.photo_path]
    loaded = iter(await asyncio.to_thread(ai.image_blocks, photo_paths))
    images: list[dict] = []
    msgs = []
    for m in day.messages:
        entry = {"time": m.created_at.strftime("%H:%M"), "content": m.content}
        if m.photo_path:
            block = next(loaded)
            if block is None:
                entry["photo_unseen"] = True
            else:
                images.append(block)
                entry["photo"] = len(images)
        msgs.append(entry)

    # 樹帶著記憶傾聽：長期記得的事＋目標日往前幾天的日記。
    # 補種時近期日記以「那一天」為基準往回看，不然樹會引用未來。
    all_memories = db.scalars(select(Memory).order_by(Memory.id)).all()
    recent_days = db.scalars(
        select(Day)
        .where(
            Day.status == "planted",
            Day.date < date,
            Day.date >= date - datetime.timedelta(days=RECENT_DIARY_DAYS),
        )
        .order_by(Day.date.desc())
        .limit(RECENT_DIARY_LIMIT)
    ).all()
    recent_diaries = [
        {
            "date": d.date.isoformat(),
            "emotion": d.emotion or models.DEFAULT_EMOTION,
            "diary": (d.diary_text or "")[:RECENT_DIARY_CHARS],
        }
        for d in reversed(recent_days)
    ]

    prompt = prompts.plant_prompt(
        msgs,
        # 用蓋章存下的那題，不重算——題庫變動後重算會對不上當天真正問過的
        question=day.question or questions.question_for(date),
        days_ago=days_ago,
        memories=[m.content for m in all_memories[-MEMORY_PROMPT_LIMIT:]],
        recent_diaries=recent_diaries,
    )
    data = await ai.ask(prompt, prompts.PLANT_SCHEMA, images=images, profile="plant")

    diary = str(data.get("diary") or "").strip()
    tree_reply = str(data.get("tree_reply") or "").strip()
    if not diary or not tree_reply:
        raise ai.AIError("日記或樹的回覆是空的")

    # 等太久、另一次接手而且先種好了：那棵才算數，不蓋掉它、也不重複記下記憶
    db.refresh(day)
    if day.status == "planted":
        return day_dict(day, date)

    day.diary_text = diary
    day.emotion = ai.normalize_emotion(data.get("emotion"))
    day.tree_reply = tree_reply
    # 順手留下的回望線索：欄位壞掉就當沒有，比照 memory 不拖垮種樹
    day.keywords_json = json.dumps(
        ai.normalize_keywords(data.get("keywords"), PLANT_KEYWORD_LIMIT),
        ensure_ascii=False,
    )
    day.status = "planted"
    day.planted_at = models.now_local()

    # 週一看過上週的週報，才回頭補種週日：那份週報裡沒有這一天，放掉它，
    # 下次打開重新整理
    db.execute(delete(WeeklyReport).where(WeeklyReport.week_start == week_start_of(date)))

    # 順手記下值得長期記住的事（搭種樹的便車，不另外呼叫 AI）。
    # 記憶欄位壞掉就當沒有——不能因為記憶失敗讓種樹跟著失敗。
    existing = {m.content for m in all_memories}
    for text in ai.normalize_memories(data.get("memory"), PLANT_MEMORY_LIMIT):
        if text not in existing:
            db.add(Memory(content=text, source_date=date))

    db.commit()
    return day_dict(day, date)


@app.post("/api/today/plant")
async def plant_today(db=Depends(get_db)):
    now = models.now_local()
    return await plant_day(db, models.effective_date(now), now)


@app.post("/api/days/{date_str}/plant")
async def plant_past_day(date_str: str, db=Depends(get_db)):
    """補種那天忘了按的樹。窗口見 BACKFILL_WINDOW_DAYS。"""
    try:
        date = datetime.date.fromisoformat(date_str)
    except ValueError:
        raise HTTPException(400, "日期格式應為 YYYY-MM-DD")
    return await plant_day(db, date, models.now_local())


# ---------- 森林 ----------


@app.get("/api/days")
def list_days(month: str, db=Depends(get_db)):
    try:
        year, mon = month.split("-")
        start = datetime.date(int(year), int(mon), 1)
    except ValueError:
        raise HTTPException(400, "month 格式應為 YYYY-MM")
    end = (start.replace(day=28) + datetime.timedelta(days=4)).replace(day=1)
    days = db.scalars(
        select(Day)
        .where(Day.date >= start, Day.date < end)
        .options(selectinload(Day.messages))
        .order_by(Day.date)
    ).all()
    # 種下的樹，加上留了話卻沒收尾的日子。後者只是給一個回得去的入口——
    # 讓人看得到自己說過什麼，不是在月曆上標記「未完成」。
    return [
        {"date": d.date.isoformat(), "emotion": d.emotion, "status": d.status}
        for d in days
        if d.status == "planted" or d.messages
    ]


@app.get("/api/days/{date_str}")
def get_day(date_str: str, db=Depends(get_db)):
    try:
        date = datetime.date.fromisoformat(date_str)
    except ValueError:
        raise HTTPException(400, "日期格式應為 YYYY-MM-DD")
    day = db.scalar(select(Day).where(Day.date == date))
    if day is None:
        raise HTTPException(404, "這一天還是安靜的土壤")
    return day_dict(day, date)


# ---------- 樹記得的事 ----------


def let_go_of(db, m: Memory) -> None:
    """放下一條記憶，留個記號讓匯入舊檔時不會把它帶回來。"""
    db.merge(ForgottenMemory(content_hash=models.memory_hash(m.content)))
    db.delete(m)


def memory_dict(m: Memory) -> dict:
    return {
        "id": m.id,
        "content": m.content,
        "source_date": m.source_date.isoformat(),
        "created_at": m.created_at.isoformat(),
    }


@app.get("/api/memories")
def list_memories(db=Depends(get_db)):
    """樹記得的事，最新記下的在前。看不見的記憶比沒有記憶更可怕。"""
    rows = db.scalars(select(Memory).order_by(Memory.id.desc())).all()
    return [memory_dict(m) for m in rows]


@app.delete("/api/memories/{memory_id}")
def delete_memory(memory_id: int, db=Depends(get_db)):
    """讓樹放下一件事。刪了就是刪了——之後的種樹與週報都不會再看到它。"""
    m = db.get(Memory, memory_id)
    if m is None:
        raise HTTPException(404, "樹已經放下這件事了")
    let_go_of(db, m)
    db.commit()
    return {"ok": True}


# ---------- 週報 ----------


# 一次只整理一份：同時要同一週（兩個分頁、連點）不必付兩次錢，
# 兩週一起整理還會互相蓋掉對記憶的修改
report_lock = asyncio.Lock()


def week_start_of(date: datetime.date) -> datetime.date:
    return date - datetime.timedelta(days=date.weekday())


@app.get("/api/reports/{week_start}")
async def get_report(week_start: str, db=Depends(get_db)):
    try:
        ws = datetime.date.fromisoformat(week_start)
    except ValueError:
        raise HTTPException(400, "日期格式應為 YYYY-MM-DD")
    if ws.weekday() != 0:
        raise HTTPException(400, "week_start 應為週一")

    week_end = ws + datetime.timedelta(days=6)
    today = models.effective_date(models.now_local())
    if week_end >= today:
        return {"status": "growing", "message": "這週還在生長中 🌱"}
    # 整理好的直接給，不必排隊：別週正在整理時，看過的這週不該跟著等
    if cached := cached_report(db, ws):
        return cached
    async with report_lock:
        return await weekly_report(db, ws, week_end)


def cached_report(db, ws: datetime.date) -> dict | None:
    cached = db.scalar(select(WeeklyReport).where(WeeklyReport.week_start == ws))
    if cached is None:
        return None
    return {
        "status": "ready",
        "report": json.loads(cached.content_json),
        "generated_at": cached.created_at.isoformat(),
    }


async def weekly_report(db, ws: datetime.date, week_end: datetime.date) -> dict:
    # 排隊的時候，前面那個可能已經把這一週整理好了
    if cached := cached_report(db, ws):
        return cached

    planted = (
        select(Day)
        .where(Day.date >= ws, Day.date <= week_end, Day.status == "planted")
        .order_by(Day.date)
    )
    days = db.scalars(planted).all()
    if not days:
        return {"status": "empty", "message": "這一週是安靜的土壤"}

    diaries = [
        {
            "date": d.date.isoformat(),
            "emotion": d.emotion or models.DEFAULT_EMOTION,
            "diary": d.diary_text or "",
        }
        for d in days
    ]
    mems = db.scalars(select(Memory).order_by(Memory.id)).all()
    mem_ids = [m.id for m in mems]
    try:
        data = await ai.ask(
            prompts.weekly_prompt(diaries, memories=[m.content for m in mems]),
            prompts.weekly_schema(with_memories=bool(mems)),
            profile="weekly",
        )
    except ai.AIError as e:
        raise ai_http_error(e)

    report = {
        "good_things": [str(x) for x in (data.get("good_things") or [])],
        "bad_things": [str(x) for x in (data.get("bad_things") or [])],
        "keywords": [str(x) for x in (data.get("keywords") or [])],
        "advice": str(data.get("advice") or ""),
    }

    generated_at = models.now_local()
    result = {
        "status": "ready",
        "report": report,
        "generated_at": generated_at.isoformat(),
    }
    db.expire_all()
    # 整理的這段時間那一週又補種了一天：這份給人看，但不存，
    # 下次打開把那天也整理進去
    if len(db.scalars(planted).all()) != len(diaries):
        return result

    # 記憶整理：AI 只拿得到現有清單，所以使用者刪掉的事不會復活。整理途中才放下
    # 的也一樣——合併後的句子可能還帶著那件事，這次就不套用，留給下一份週報。
    # 回空清單視為可疑——樹不該在一次週報裡忘掉所有事——不套用。
    still_there = set(db.scalars(select(Memory.id)).all())
    if mems and all(m_id in still_there for m_id in mem_ids):
        curated = ai.normalize_memories(data.get("memories"), MEMORY_KEEP_LIMIT)
        if curated:
            today_date = models.effective_date(models.now_local())
            existing = {m.content for m in mems}
            for text in curated:
                if text not in existing:
                    db.add(Memory(content=text, source_date=today_date))
            keep = set(curated)
            for m in mems:
                if m.content not in keep:
                    let_go_of(db, m)
    db.add(
        WeeklyReport(
            week_start=ws,
            content_json=json.dumps(report, ensure_ascii=False),
            created_at=generated_at,
        )
    )
    db.commit()
    return result


# ---------- AI 費用 ----------


@app.get("/api/usage")
def usage_by_month(db=Depends(get_db)):
    """按月加總的 AI 估算費用，最近的月份在前。

    只給到月：每天花多少跟那天說了多少話直接相關，拆到天就成了另一種
    「今天的數字」。金額依 ai.PRICES 估算，帳單以 Claude Console 為準。
    """
    months: dict[str, dict] = {}
    for row in db.scalars(select(ApiUsage).order_by(ApiUsage.created_at.desc())):
        key = row.created_at.strftime("%Y-%m")
        m = months.setdefault(
            key,
            {
                "month": key,
                "total_usd": 0.0,
                "plant_usd": 0.0,
                "weekly_usd": 0.0,
                # 模型不在價目表上的呼叫，算不出錢，只能說有這幾次
                "unpriced_calls": 0,
            },
        )
        if row.cost_usd is None:
            m["unpriced_calls"] += 1
            continue
        m["total_usd"] += row.cost_usd
        if row.purpose in ("plant", "weekly"):
            m[f"{row.purpose}_usd"] += row.cost_usd
    return {
        "months": list(months.values()),
        "total_usd": sum(m["total_usd"] for m in months.values()),
    }


# ---------- 匯出 ----------


@app.get("/api/export")
def export_all(db=Depends(get_db)):
    """完整匯出日記資料，供備份與遷移。

    日記是不可再生的資料，不該只存在一個 SQLite 檔裡。相片本身不含
    在這份 JSON（只記檔名），完整備份請連同資料目錄的 photos/ 一起。
    """
    days = db.scalars(select(Day).order_by(Day.date)).all()
    reports = db.scalars(select(WeeklyReport).order_by(WeeklyReport.week_start)).all()
    payload = {
        "exported_at": models.now_local().isoformat(),
        "data_dir": str(models.DATA_DIR),
        "days": [
            {
                "date": d.date.isoformat(),
                "status": d.status,
                "question": d.question,
                "diary": d.diary_text,
                "emotion": d.emotion,
                "tree_reply": d.tree_reply,
                "keywords": day_keywords(d),
                "planted_at": d.planted_at.isoformat() if d.planted_at else None,
                "messages": [
                    {
                        "content": m.content,
                        "photo": m.photo_path,
                        "created_at": m.created_at.isoformat(),
                    }
                    for m in d.messages
                ],
            }
            for d in days
        ],
        "weekly_reports": [
            {
                "week_start": w.week_start.isoformat(),
                "report": json.loads(w.content_json),
                "created_at": w.created_at.isoformat(),
            }
            for w in reports
        ],
        "memories": [
            memory_dict(m)
            for m in db.scalars(select(Memory).order_by(Memory.id)).all()
        ],
    }
    stamp = models.now_local().strftime("%Y%m%d")
    return Response(
        json.dumps(payload, ensure_ascii=False, indent=2),
        media_type="application/json",
        headers={
            "Content-Disposition": f'attachment; filename="treesay-{stamp}.json"'
        },
    )


# ---------- 匯入 ----------

IMPORT_UNREADABLE = "這份檔案樹讀不懂 🍂 請確認是樹說匯出的 JSON。"


class ImportMessage(BaseModel):
    content: str = ""
    photo: str | None = None
    created_at: datetime.datetime


class ImportDay(BaseModel):
    date: datetime.date
    status: str = "collecting"
    question: str | None = None
    diary: str | None = None
    emotion: str | None = None
    tree_reply: str | None = None
    keywords: list = []
    planted_at: datetime.datetime | None = None
    messages: list[ImportMessage] = []


class ImportReport(BaseModel):
    week_start: datetime.date
    report: dict
    created_at: datetime.datetime | None = None


class ImportMemory(BaseModel):
    content: str
    source_date: datetime.date
    created_at: datetime.datetime | None = None


class ImportPayload(BaseModel):
    """/api/export 吐出的那份 JSON。多出來的欄位（exported_at、data_dir、id）略過。"""

    days: list[ImportDay] = []
    weekly_reports: list[ImportReport] = []
    memories: list[ImportMemory] = []


def backup_database(db) -> Path | None:
    """匯入動筆之前，把整個資料庫先複製一份放在旁邊。

    用 SQLite 自己的 backup API 而不是直接 copy 檔案：連線開著的時候 copy，
    可能抄到寫到一半的頁面。檔名帶時間戳、放在 treesay.db 隔壁，
    要還原就把它改回 treesay.db。
    """
    src_path = db.get_bind().url.database
    if not src_path or src_path == ":memory:":
        return None
    src_path = Path(src_path)
    dest = src_path.with_name(
        f"{src_path.name}.bak-{models.now_local():%Y%m%d-%H%M%S}"
    )
    src = sqlite3.connect(src_path)
    dst = sqlite3.connect(dest)
    try:
        src.backup(dst)
    finally:
        dst.close()
        src.close()
    return dest


@app.post("/api/import")
async def import_all(file: UploadFile = File(...), db=Depends(get_db)):
    """把 /api/export 的 JSON 匯回來（換電腦、重灌之後）。

    只加不蓋：本機已經有的那一天、那一週、同一條記憶都跳過，匯入的版本
    不會覆蓋你後來寫的東西——日記不該因為一次匯入而默默少掉。寫入前先
    備份整個資料庫（見 backup_database）。相片不在 JSON 裡，檔名照存，
    把 photos/ 複製回來、檔名對得上就會重新顯示。
    """
    raw = await file.read()
    try:
        payload = ImportPayload.model_validate_json(raw)
    except ValidationError:
        raise HTTPException(400, IMPORT_UNREADABLE)

    backup = backup_database(db)

    # 話全收回、什麼都沒留下的那天不算「已經有的一天」：讓出位置給匯入的
    for empty in db.scalars(
        select(Day).where(Day.status == "collecting", ~Day.messages.any())
    ):
        if any(d.date == empty.date for d in payload.days):
            db.delete(empty)
    db.flush()
    existing_dates = set(db.scalars(select(Day.date)).all())
    existing_weeks = set(db.scalars(select(WeeklyReport.week_start)).all())
    existing_memories = set(db.scalars(select(Memory.content)).all())
    forgotten = set(db.scalars(select(ForgottenMemory.content_hash)).all())
    result = {
        "backup": str(backup) if backup else None,
        "days_added": 0,
        "days_skipped": 0,
        "reports_added": 0,
        "reports_skipped": 0,
        "memories_added": 0,
        "memories_skipped": 0,
        "photos_missing": 0,
    }

    for d in payload.days:
        if d.date in existing_dates:
            result["days_skipped"] += 1
            continue
        existing_dates.add(d.date)
        # 匯出當下卡在 planting 的那天，進來當作還在收集；種好了才算種好
        planted = d.status == "planted" and bool(d.diary) and bool(d.tree_reply)
        day = Day(
            date=d.date,
            status="planted" if planted else "collecting",
            # 匯出沒帶問題的舊資料，照 Day 誕生時的規則蓋章
            question=d.question or questions.question_for(d.date),
            diary_text=d.diary if planted else None,
            emotion=ai.normalize_emotion(d.emotion) if planted else None,
            tree_reply=d.tree_reply if planted else None,
            keywords_json=json.dumps(
                ai.normalize_keywords(d.keywords, PLANT_KEYWORD_LIMIT),
                ensure_ascii=False,
            )
            if planted
            else None,
            planted_at=d.planted_at if planted else None,
        )
        for m in d.messages:
            # 檔名照存不丟（丟了就永遠接不回來），但跑出 photos 資料夾的路徑不認
            file = photo_file(m.photo) if m.photo else None
            if m.photo and not (file and file.is_file()):
                result["photos_missing"] += 1
            day.messages.append(
                Message(
                    content=m.content,
                    photo_path=m.photo if file else None,
                    created_at=m.created_at,
                )
            )
        db.add(day)
        result["days_added"] += 1

    for w in payload.weekly_reports:
        if w.week_start in existing_weeks:
            result["reports_skipped"] += 1
            continue
        existing_weeks.add(w.week_start)
        db.add(
            WeeklyReport(
                week_start=w.week_start,
                content_json=json.dumps(w.report, ensure_ascii=False),
                created_at=w.created_at or models.now_local(),
            )
        )
        result["reports_added"] += 1

    for mem in payload.memories:
        # 放下過的也不再進來：刪了就是刪了，匯入舊檔也不會復活
        if mem.content in existing_memories or models.memory_hash(mem.content) in forgotten:
            result["memories_skipped"] += 1
            continue
        existing_memories.add(mem.content)
        db.add(
            Memory(
                content=mem.content,
                source_date=mem.source_date,
                created_at=mem.created_at or models.now_local(),
            )
        )
        result["memories_added"] += 1

    db.commit()
    return result


@app.api_route("/api/{path:path}", methods=["GET", "POST", "PUT", "PATCH", "DELETE"])
def api_not_found(path: str):
    """擋在 SPA fallback 前面，避免打錯的 API 路徑拿到 200 HTML。"""
    raise HTTPException(404, f"沒有這個 API：/api/{path}")


# 掛在 "/" 會攔截所有路徑，必須放在全部 API 路由之後
if FRONTEND_DIST.is_dir():
    app.mount("/", SPAStaticFiles(directory=FRONTEND_DIST, html=True), name="frontend")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host="127.0.0.1", port=8000)
