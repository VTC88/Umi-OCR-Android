"""Freeze independent synthetic test pages; no network or private handwriting."""
from pathlib import Path
import hashlib,json,sys
from PIL import Image, ImageDraw, ImageFont

out=Path(sys.argv[1])
out.mkdir(exist_ok=True,parents=True)
font=Path(sys.argv[2]) if len(sys.argv)>2 else Path("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc")
gold={}
def page(name,w,h,size,lines,fields,fill="#20242a",background="#ffffff"):
    face=ImageFont.truetype(str(font),size,index=2)
    img=Image.new("RGB",(w,h),background)
    canvas=ImageDraw.Draw(img)
    words=[]
    boxes=[]
    for y,text in lines:
        box=canvas.textbbox((36,y),text,font=face)
        assert box[2]<w and box[3]<h,(name,text,box)
        words.append(text)
        boxes.append(box)
        canvas.text((36,y),text,fill=fill,font=face)
    file=out/(name+".png")
    img.save(file)
    gold[file.name]=dict(lines=words,boxes=boxes,fields=fields,sha256=hashlib.sha256(file.read_bytes()).hexdigest())

def rows(lines,delta):
    return [(36+i*delta,text) for i,text in enumerate(lines)]

page("ledger",1000,830,38,rows([
    "华南门店到货复核记录",
    "采购数量 125 台，已售 48 台，剩余 77 台。",
    "含税成本为 1250.50 元，物流费为 16.80 元。",
    "截至周五，售后退货率为 2.4%。",
    "张明负责签收，李华安排入库。",
    "批次编码 SZ-2605，结算日期 2026-05-12。",
    "待交付数量与库存数量请分开统计。",
    "质保期为 180 天，不含人为损坏。",
    "导出格式 PDF，归档版本 v3.4.2。",
    "核对结束后请保留原始订单。"
],74),["125台","48台","77台","1250.50元","16.80元","2.4%","张明","李华","SZ-2605","2026-05-12","180天","PDF","v3.4.2"])

page("traditional",720,704,27,rows([
    "週末讀書會活動通知",
    "請攜帶借閱證，提早十分鐘入場。",
    "報到地點在圖書館二樓服務臺。",
    "第一場從上午九點半開始。",
    "請勿攜帶飲料進入閱覽室。",
    "活動期間手機請切換為靜音模式。",
    "預約截止日期為 12 月 18 日。",
    "洽詢電話：8234 5678。",
    "聯絡人陳美玲，分機 302。",
    "歡迎各位讀者報名參加。"
],62),["借閱證","圖書館","服務臺","閱覽室","12月18日","8234","5678","陳美玲","302"],fill="#757575",background="#eeeeee")

page("night",920,2048,40,rows([
    "夜間配送交接單",
    "出发前请检查订单和货物是否一致。",
    "车厢内温度设置为 18.5 度。",
    "送达后，请将签收单放回文件袋。",
    "站点编号：GZ-528，路线编号：246。",
    "第一批共计 36 箱，第二批共计 52 箱。",
    "雨天路面湿滑，请注意行车安全。",
    "配送时间为 19:30 至 22:00。",
    "交接人王小军，复核人刘洁。",
    "请在完成后上传完整的交接记录。",
    "下次检查日期为五月二十日。",
    "仓库联系电话：8765 4321。",
    "送货地址以纸质订单为准。",
    "如有异常，请及时通知负责人。",
    "值班人员确认后方可离开。"
],124),["18.5度","GZ-528","246","36箱","52箱","19:30","22:00","王小军","刘洁","8765","4321"],fill="#ebedf0",background="#141920")

# A true screenshot seam at 2400 / 3000, with deliberate repeated wording.
page("seam",720,3960,36,[
    (80,"出库清单第一段"), (740,"重复内容不得漏行"), (2010,"第一批数量 47 件"),
    (2376,"第二批数量 53 件"), (2605,"合计数量 100 件"),
    (2976,"物流费用 29.80 元"), (3310,"重复内容不得漏行"), (3810,"出库清单最后一段")
],["47件","53件","100件","29.80元","最后一段"])

(out/"gold.json").write_text(json.dumps(gold,ensure_ascii=False,indent=2)+"\n")
print("font",hashlib.sha256(font.read_bytes()).hexdigest())
print("gold",hashlib.sha256((out/"gold.json").read_bytes()).hexdigest())
