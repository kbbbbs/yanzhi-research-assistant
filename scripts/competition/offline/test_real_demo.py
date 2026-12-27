"""Release gate tests. These exercise receipt validation only."""
import copy
import hashlib
from pathlib import Path
import tempfile
import unittest

import launch_http
from stage import PAPERS


def demo_draft(scope, version, rev=1):
    return (f"# 图像实验\n\n核验稿 · 范围 {scope}\n\n"
            "在本次选定的资料中，图像的局部注意力实验已有报告。 [1]\n\n"
            f"## 来源\n\n[1] Image Transformer. 研究 {version}\n\n"
            + "".join(f"parmar18a.pdf，版本 {version}，解析修订 {rev}，第 {page} 页，块 abc，码点 [0,4)\n\n> 原文片段\n\n"
                      for page in [5,6]))


class DemoReceiptTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.results = Path(folder.name)
        self.markdown = self.results/"real-B.md"
        self.markdown.write_bytes(demo_draft("scopeB","ft").encode())
        pins = [PAPERS[k] for k in ("1706.03762v7.pdf","1706.03762v1.pdf","parmar18a.pdf")]
        versions=[dict(versionId=v,workId=w,parseRev=1,sha256=h)
                  for v,w,h in zip(["v7","v1","ft"],["original","original","ft"],pins)]
        self.proof = dict(ocrPolicy="auto", realHTTP={
            tag:dict(runId="run"+tag,scopeId="scope"+tag,verdicts=[
                "SUPPORTED" if tag=="B" else "INSUFFICIENT","INSUFFICIENT","INSUFFICIENT"],
                parentRunId={"A":None,"B":"runA","C":"runB"}[tag],adoptable=[tag=="B",False,False],
                versions=copy.deepcopy(versions[:3 if tag=="B" else 2]),
                checked=[3 if tag=="B" else 2]*3, calls=0, originals=pins[:3 if tag=="B" else 2])
            for tag in "ABC"})
        self.proof["realHTTP"].update(
            writing=dict(bRevision=2,cStatus=422,cUnchanged=True,foreignEvidence=404,foreignTicket=404,
                         markdownSha256=hashlib.sha256(self.markdown.read_bytes()).hexdigest()),
            restart=dict(unchanged=["A","B","C"],sameDraft=True,sameExport=True,foreignDraft=404))

    def test_rehashed_wrong_download_still_fails(self):
        text=self.markdown.read_text("utf-8")
        for bad in ("# 图像",text.replace("范围 scopeB","范围 scopeA"),text.replace("## 来源","音频也已证实。\n\n## 来源"),
                    text.replace("图像的","音频的"),text.replace("第 5 页","第 6 页"),
                    text.replace("版本 ft","版本 v7"),text.replace("解析修订 1","解析修订 2")):
            self.markdown.write_bytes(bad.encode())
            self.proof["realHTTP"]["writing"]["markdownSha256"]=hashlib.sha256(bad.encode()).hexdigest()
            with self.subTest(case=bad[:50]),self.assertRaises(ValueError):
                launch_http.verify_demo(self.proof,self.results,"real-default")

    def test_parent_work_group_and_eligibility_are_mandatory(self):
        for index,field,value in ((1,"workId","other"),(2,"workId","original"),(0,"versionId","v1")):
            changed=copy.deepcopy(self.proof)
            changed["realHTTP"]["B"]["versions"][index][field]=value
            with self.subTest(field=field,index=index),self.assertRaises(ValueError):
                launch_http.verify_demo(changed,self.results,"real-default")
        for section,key,value in (("C","parentRunId","runA"),("B","parentRunId",None),
                                  ("A","adoptable",[True,False,False]),("B","adoptable",[True,True,False]),
                                  ("C","adoptable",[False,False,True])):
            changed=copy.deepcopy(self.proof)
            changed["realHTTP"][section][key]=value
            with self.subTest(section=section,key=key),self.assertRaises(ValueError):
                launch_http.verify_demo(changed,self.results,"real-default")

    def test_demo_rejects_missing_restart_foreign_scope_and_changed_export(self):
        validate=launch_http.verify_demo
        validate(self.proof,self.results,"real-default")
        with self.assertRaises(ValueError): validate(self.proof,self.results,"real-scope")
        for section,key,value in (("B","calls",1),("C","runId","runB"),("C","originals",["v7","ft"]),
                                  ("A","checked",[1,2,2]),("B","verdicts",["SUPPORTED"]*3),
                                  ("restart","sameDraft",False),("restart","foreignDraft",200),
                                  ("writing","cStatus",200),("writing","cUnchanged",False)):
            changed=copy.deepcopy(self.proof)
            changed["realHTTP"][section][key]=value
            with self.assertRaises(ValueError): validate(changed,self.results,"real-default")
        self.markdown.write_bytes(b"unverified")
        with self.assertRaises(ValueError): validate(self.proof,self.results,"real-default")

    def test_compose_allows_explicit_policy_and_grobid_target(self):
        text=(Path(__file__).resolve().parents[3]/"research.compose.yml").read_text("utf-8")
        self.assertIn('RESEARCH_OCR_POLICY: ${RESEARCH_OCR_POLICY:-auto}', text)
        self.assertIn('GROBID_URL: ${GROBID_URL-http://grobid:8070}',text)

