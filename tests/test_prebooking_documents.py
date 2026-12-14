import hashlib
import io
import json
import zipfile
from email.message import EmailMessage
from pathlib import Path

import pytest
from PIL import Image

from core.prebooking_documents import AttachmentImporter, GemmaDocumentExtractor, detect_type, strict_local_datetime
from zoneinfo import ZoneInfo


def png():
    data=io.BytesIO();Image.new("RGB",(100,100),"white").save(data,"PNG");return data.getvalue()


def ics(start="20261114T090000",end="20261114T110000",extra=""):
    return ("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nBEGIN:VEVENT\r\nUID:exam-1\r\nSUMMARY:Data Structures Exam\r\n"
            f"DTSTART;TZID=Asia/Kolkata:{start}\r\nDTEND;TZID=Asia/Kolkata:{end}\r\n{extra}END:VEVENT\r\nEND:VCALENDAR\r\n").encode()


def test_original_bytes_hash_and_actual_type_survive_import(tmp_path):
    raw=png();doc=AttachmentImporter(tmp_path).read(raw,"../../ticket.pdf")
    assert doc.mime=="image/png" and doc.filename=="ticket.pdf"
    assert doc.sha256==hashlib.sha256(raw).hexdigest()
    assert Path(doc.original_path).read_bytes()==raw and doc.pages[0].image==raw
    assert len(list(tmp_path.iterdir()))==1
    again=AttachmentImporter(tmp_path).read(raw,"another.png")
    assert again.document_id==doc.document_id


def test_ics_actual_times_are_deterministic_without_model(tmp_path):
    doc=AttachmentImporter(tmp_path).read(ics(),"timetable.ics")
    def forbidden(*args):raise AssertionError("ICS must not require Gemma")
    result=GemmaDocumentExtractor(forbidden).extract("EXAM",[doc])
    assert result["provider"]=="RFC5545_PARSER" and len(result["records"])==1
    fields=result["records"][0]["fields"]
    assert fields["start"]["normalized"]=="2026-11-14T09:00:00+05:30"
    assert fields["end"]["normalized"]=="2026-11-14T11:00:00+05:30"
    assert fields["start"]["document_id"]==doc.document_id


def test_multiple_events_and_recurrence_review(tmp_path):
    source=ics().decode();event=source[source.index("BEGIN:VEVENT"):source.index("END:VEVENT")+len("END:VEVENT")]
    source=source.replace("END:VCALENDAR",event.replace("exam-1","exam-2")+"\r\nEND:VCALENDAR")
    assert len(AttachmentImporter(tmp_path).read(source.encode(),"multi.ics").calendar_records)==2
    d=AttachmentImporter(tmp_path).read(ics(extra="RRULE:FREQ=DAILY;COUNT=3\r\n"),"recurrence.ics")
    assert d.calendar_records[0]["status"]=="NEEDS_REVIEW"


def test_eml_imports_only_supplied_attachments_with_minimal_provenance(tmp_path):
    email=EmailMessage();email['From']='registrar@example.test';email['Subject']='Exam timetable'
    email.set_content("Private unrelated body must not become model context")
    email.add_attachment(ics(),maintype='text',subtype='calendar',filename='exam.ics')
    doc=AttachmentImporter(tmp_path).read(email.as_bytes(),"notice.eml")
    assert len(doc.children)==1 and doc.pages==[]
    assert set(doc.provenance)=={'sender','subject','attachment_names'}
    assert 'unrelated' not in json.dumps(doc.metadata())


def test_docx_and_xlsx_actual_containers_and_csv(tmp_path):
    def archive(files):
        out=io.BytesIO()
        with zipfile.ZipFile(out,'w') as z:
            for name,text in files.items():z.writestr(name,text)
        return out.getvalue()
    raw=archive({'word/document.xml':'<w:document xmlns:w="w"><w:p><w:r><w:t>Exam 14 November 2026 09:00–11:00</w:t></w:r></w:p></w:document>'})
    assert '09:00' in AttachmentImporter(tmp_path).read(raw,'exam.docx').pages[0].text
    raw=archive({'xl/workbook.xml':'<workbook/>','xl/worksheets/sheet1.xml':'<worksheet xmlns="s"><row><c r="A1" t="inlineStr"><is><t>Exam start 09:00</t></is></c></row></worksheet>'})
    assert '09:00' in AttachmentImporter(tmp_path).read(raw,'exam.xlsx').pages[0].text
    assert '11:00' in AttachmentImporter(tmp_path).read(b'Subject,Start,End\nDS,09:00,11:00\n','exam.csv').pages[0].text


def test_scanned_and_text_pdf_pages_reach_model_as_images(tmp_path):
    import fitz
    pdf=fitz.open();page=pdf.new_page();page.insert_text((30,40),'Exam 14 November 2026 09:00-11:00')
    pdf.new_page().insert_image(fitz.Rect(0,0,100,100),stream=png())
    doc=AttachmentImporter(tmp_path).read(pdf.tobytes(),'exam.pdf');pdf.close()
    seen=[]
    def infer(prompt,pages):seen.extend(pages);return {'records':[]}
    GemmaDocumentExtractor(infer).extract('EXAM',[doc])
    assert len(seen)==2 and all(p.image for _,p in seen)


def test_qr_independent_vision_source_fields_and_reporting_are_separate(tmp_path):
    doc=AttachmentImporter(tmp_path).read(png(),'no-qr.png')
    def field(value):return dict(value=value,normalized=value,document_id=doc.document_id,page=1,source_text='',visual_region=[0,0,1,1],confidence=.95)
    def infer(prompt,pages):
        assert pages[0][1].image==png() and 'No QR is required' in prompt
        return {'records':[{'fields':{'exam_name':field('DS Exam'),'start':field('2026-11-14T09:00:00+05:30'),
            'end':field('2026-11-14T11:00:00+05:30'),'reporting_time':field('08:30')}}]}
    r=GemmaDocumentExtractor(infer).extract('EXAM',[doc])['records'][0]
    assert r['status']=='EXTRACTED' and r['fields']['reporting_time']['normalized']=='08:30'
    assert r['fields']['start']['normalized'].endswith('09:00:00+05:30')


@pytest.mark.parametrize('missing',['start','end'])
def test_missing_time_never_guessed_and_low_confidence_needs_review(tmp_path,missing):
    doc=AttachmentImporter(tmp_path).read(png(),'ticket.png')
    r=GemmaDocumentExtractor(lambda *_:{'records':[{'fields':{}}]}).extract('EXAM',[doc])
    assert r['records'][0]['status']=='NEEDS_REVIEW' and missing not in r['records'][0]['fields']


def test_invalid_source_and_model_failure_cannot_create_schedule(tmp_path):
    doc=AttachmentImporter(tmp_path).read(png(),'ticket.png')
    def fail(*_):raise ConnectionError('offline')
    r=GemmaDocumentExtractor(fail).extract('MOVIE',[doc])
    assert r['status']=='NEEDS_REVIEW' and r['requires_confirmation'] and not r['records']
    assert Path(doc.original_path).exists()
    r=GemmaDocumentExtractor(lambda *_:{'records':[{'fields':{'start':{'document_id':'fabricated','normalized':'2026-11-14T09:00:00Z'}}}]}).extract('EXAM',[doc])
    assert r['records'][0]['fields']=={} and r['records'][0]['status']=='NEEDS_REVIEW'


def test_ambiguous_dst_is_reviewed_not_silently_reinterpreted():
    with pytest.raises(ValueError):strict_local_datetime('2026-11-01T01:30:00',ZoneInfo('America/New_York'))
    with pytest.raises(ValueError):strict_local_datetime('2026-03-08T02:30:00',ZoneInfo('America/New_York'))
    assert strict_local_datetime('2026-11-01T01:30:00-04:00',ZoneInfo('America/New_York')).utcoffset().total_seconds()==-14400


def test_xml_entities_and_generic_archives_are_rejected(tmp_path):
    output=io.BytesIO()
    with zipfile.ZipFile(output,'w') as z:z.writestr('evil.exe',b'not a document')
    with pytest.raises(ValueError):detect_type(output.getvalue(),'fake.docx')
    from core.prebooking_documents import _xml
    with pytest.raises(ValueError):_xml(b'<!DOCTYPE root [<!ENTITY x SYSTEM "file:///secret">]><root>&x;</root>')
