"""Real local Gemma smoke tests on clearly labelled synthetic documents; no live bookings."""
from pathlib import Path
import argparse
import json
import sys
import time

from PIL import Image, ImageDraw, ImageFont
from core.prebooking_documents import AttachmentImporter, GemmaDocumentExtractor


def fixture(root, name, lines, qr=False, unreadable=False):
    canvas=Image.new('RGB',(1200,1000),'white');d=ImageDraw.Draw(canvas)
    regular=ImageFont.truetype('C:/Windows/Fonts/arial.ttf',32)
    heading=ImageFont.truetype('C:/Windows/Fonts/arialbd.ttf',38)
    d.text((45,30),'STRICTRECORDS TEST FIXTURE - NOT A VALID TICKET',font=heading,fill='black')
    for i,line in enumerate(lines):d.text((45,120+i*60),line,font=regular,fill='black')
    if qr:
        import qrcode
        code=qrcode.make('TEST-REFERENCE-QR-OPTIONAL').convert('RGB').resize((190,190))
        canvas.paste(code,(950,770))
        if unreadable:d.rectangle((960,785,1130,925),fill='grey')
    path=root/name;canvas.save(path);return path


def main():
    parser=argparse.ArgumentParser();parser.add_argument('--case',default='movie-no-qr');args=parser.parse_args()
    root=Path('.tmp/prebooking-real-gemma');root.mkdir(parents=True,exist_ok=True)
    cases={
        'movie-no-qr':('MOVIE',['MOVIE: The Test Journey','CINEMA: Example Cinema, Chennai','Show date: 14 November 2026',
            'Show start: 06:00 PM IST','Show end: 08:30 PM IST','Screen 2 | Seats A10, A11','Booking reference: TEST-MOVIE-001']),
        'movie-qr':('MOVIE',['MOVIE: The Test Journey','CINEMA: Example Cinema, Chennai','Show date: 14 November 2026',
            'Show start: 06:00 PM IST','Show end: 08:30 PM IST','Screen 2 | Seats A10, A11','Booking reference: TEST-MOVIE-002']),
        'movie-unreadable-qr':('MOVIE',['MOVIE: The Test Journey','CINEMA: Example Cinema, Chennai','Show date: 14 November 2026',
            'Show start: 06:00 PM IST','Show end: 08:30 PM IST','Screen 2 | Seats A10, A11','Booking reference: TEST-MOVIE-003']),
        'flight':('TRAVEL',['FLIGHT ITINERARY | Booking reference TEST-FLIGHT-01','Leg 1: Chennai MAA to Dubai DXB',
            'Departure: 14 November 2026 11:00 PM Asia/Kolkata','Arrival: 15 November 2026 01:30 AM Asia/Dubai',
            'Leg 2: Dubai DXB to London LHR','Departure: 15 November 2026 04:00 AM Asia/Dubai',
            'Arrival: 15 November 2026 08:00 AM Europe/London']),
        'train':('TRAVEL',['TRAIN TICKET | Booking reference TEST-TRAIN-01','Origin: Chennai Central','Destination: Bengaluru City',
            'Departure: 14 November 2026 11:00 PM Asia/Kolkata','Arrival: 15 November 2026 06:00 AM Asia/Kolkata']),
        'bus':('TRAVEL',['BUS TICKET | Booking reference TEST-BUS-01','Origin: Chennai Koyambedu Bus Terminal','Destination: Salem New Bus Stand',
            'Departure: 14 November 2026 11:30 PM Asia/Kolkata','Arrival: 15 November 2026 05:00 AM Asia/Kolkata']),
        'exam':('EXAM',['Example University | Department of Computer Science','EXAM TIMETABLE - 14 NOVEMBER 2026',
            'Test 1: Data Structures | Course code CS201','Reporting time: 08:30 AM | Exam START: 09:00 AM | END: 11:00 AM',
            'Test 2: Algorithms | Course code CS202','Reporting time: 01:30 PM | Exam START: 02:00 PM | END: 04:00 PM',
            'Venue: Main Hall | Timezone: Asia/Kolkata']),
    }
    kind,lines=cases[args.case]
    path=fixture(root,args.case+'.png',lines,qr=args.case in ('movie-qr','movie-unreadable-qr'),unreadable=args.case=='movie-unreadable-qr')
    doc=AttachmentImporter(root/'originals').read(path.read_bytes(),path.name)
    started=time.monotonic();result=GemmaDocumentExtractor().extract(kind,[doc]);result.update(
        test_fixture=True,real_inference=True,case=args.case,elapsed_seconds=round(time.monotonic()-started,2))
    report=Path('reports/prebooking-upgrade-20261113')/(args.case+'-gemma.json')
    report.write_text(json.dumps(result,indent=2),encoding='utf-8')
    print(json.dumps({'report':str(report),'status':result['status'],'records':len(result['records']),
        'provider':result['provider'],'error':result['error'],'elapsed_seconds':result['elapsed_seconds']}))


if __name__=='__main__':main()
