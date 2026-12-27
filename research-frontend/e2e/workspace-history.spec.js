import {test,expect} from "@playwright/test";

const button=(page,name)=>page.getByRole("button",{name,exact:true});
const old={id:"a",type:"review",title:"旧综述",revision:1,content:"尚无范围的原稿",adoptable:true,verificationStatus:"VERIFIED"};
const papers=[
  {id:"p1",title:"已解析",filename:"abc.txt",status:"READY",parseRevision:1,pageCount:1},
  {id:"p2",title:"已识别一部分",filename:"ABC-original.pdf",status:"PARTIAL",missingPages:[3,6],pageCount:7,parseRevision:2},
  {id:"p3",title:"失败",filename:"ABC-z.pdf",status:"FAILED"},
];
async function setup(page,empty=false){
  const writes=[];
  const list=[{id:"B",title:"其他项目",paperCount:0,lastVisitedAt:"2026-10-01T09:00:00Z"},
    {id:"A",title:"当前项目",paperCount:3,lastVisitedAt:"2026-10-04T09:00:00Z"}];
  await page.route("**/api/research/**",async route=>{
    const req=route.request(),path=new URL(req.url()).pathname.replace("/api/research","");
    const ok=json=>route.fulfill({json});
    if(path==="/auth/login")return ok({token:"mock",user:{id:12,username:"test"}});
    if(req.method()==="POST")writes.push(path);
    if(path==="/projects")return ok(empty?[]:list);
    if(path.endsWith("/visit"))return ok(list.find(x=>path.endsWith("/"+x.id+"/visit"))||{});
    if(path==="/projects/sample")return ok({id:"S",title:"Transformer 评审样例",sample:true,samplePaperIds:["p1"],sampleArtifactIds:["a"]});
    if(path.startsWith("/projects/B/"))return ok([]);
    if(path.endsWith("/papers"))return ok(papers);
    if(path.endsWith("/artifacts"))return ok([{...old,revision:2,updatedAt:"2026-10-06T16:00:00",content:"当前正文"}]);
    if(path.endsWith("/revisions"))return ok([old]);
    if(path.endsWith("/drafts"))return ok([{draftId:"d",scopeId:"s",title:"论文草稿",draftRev:2}]);
    if(path.endsWith("/tasks"))return ok([
      {id:"r",type:"review",status:"SUCCEEDED",result:old,updatedAt:"2026-10-03",input:{topic:"引文汇总"}},
      {id:"f",type:"import",status:"WAITING_INPUT",step:"补充全文",input:{title:"找寻全文"},updatedAt:"2026-10-04"},
      {id:"q",type:"future",status:"WAITING_INPUT",step:"请选择原句",input:{paperIds:["p1"]},updatedAt:"2026-10-05"},
    ]);
    if(path.endsWith("/structure"))return ok({...papers[0],blocks:[{id:"t",page:1,text:"原文待选"}]});
    return ok([]);
  });
  await page.goto("/");
  await page.getByPlaceholder("请输入用户名").fill("test");
  await page.getByPlaceholder("请输入密码").fill("mock");
  await button(page,"登录").click();
  return writes;
}
test("P10 no project offers only create and isolated sample",async({page})=>{
  await setup(page,true);
  await expect(button(page,"新建项目")).toBeVisible();
  await expect(page.locator(".main-nav")).toHaveCount(0);
  await button(page,"体验 Transformer 样例").click({timeout:4500});
  await expect(page.getByTestId("sample-context")).toContainText("预置");
});
test("P10 visit order, readable filtering, clear and cross-project isolation",async({page})=>{
  await setup(page);
  await expect(page.locator(".breadcrumb")).toContainText("当前项目");
  await button(page,"论文库").click();
  await page.getByPlaceholder("搜索标题或文件名").fill("abc");
  await page.locator(".toolbar .el-select").first().click();
  await page.getByRole("option",{name:"可阅读",exact:true}).click();
  await expect(page.locator(".paper-row")).toHaveCount(2);
  await expect(page.locator('[data-version-id="p2"]')).toContainText("缺失页 3、6");
  await page.getByPlaceholder("搜索标题或文件名").fill("no-match");
  await button(page,"清除筛选").click();
  await expect(page.locator(".paper-row")).toHaveCount(3);
  await button(page,"成果与历史").click();
  await expect(page.getByText("当前正文",{exact:true})).toBeVisible();
  await page.locator(".project-switcher .el-select").click();
  await page.getByRole("option",{name:/其他项目/}).click();
  await button(page,"成果与历史").click();
  await expect(page.getByText("项目中还没有成果")).toBeVisible();
  await expect(page.getByText("当前正文",{exact:true})).toHaveCount(0);
});
test("P10 history filters and read-only fallback keep the original revision isolated",async({page})=>{
  const writes=await setup(page);
  await button(page,"成果与历史").click({timeout:5000});
  const box=page.getByTestId("history-library");
  await box.getByLabel("成果标题").fill("旧综");
  await box.getByLabel("成果类型").selectOption("review");
  await box.getByLabel("关联任务").selectOption("r");
  await box.getByLabel("起始日期").fill("2026-10-06");
  await box.getByLabel("截止日期").fill("2026-10-06");
  await expect(box.locator("[data-entry]")).toHaveCount(1);
  await box.getByLabel("回看修订").selectOption("1");
  await expect(box).toContainText("历史数据不完整");
  await expect(box).toContainText("尚无范围的原稿");
  await expect(box).not.toContainText("已核验");
  await expect(button(box,"编辑草稿")).toHaveCount(0);
  await box.getByLabel("成果类型").selectOption("chart");
  await expect(button(box,"前往创建数据图表")).toBeVisible();
  await button(box,"清除筛选").click();
  await expect(box.locator("[data-entry]")).toHaveCount(2);
  expect(writes.filter(x=>!x.endsWith("/visit"))).toEqual([]);
});
test("P10 workbench offers pending next steps without replaying a task",async({page})=>{
  const writes=await setup(page);
  await button(page,"科研工作台").click();
  const box=page.getByTestId("recent-work");
  await expect(box).toContainText("论文草稿");
  await button(box,"补充全文").click();
  await expect(page.locator(".breadcrumb")).toContainText("检索与追踪");
  await button(page,"科研工作台").click();
  await button(box,"选择原文").click();
  await expect(page.locator(".breadcrumb")).toContainText("阅读与翻译");
  expect(writes.filter(x=>!x.endsWith("/visit"))).toEqual([]);
});
test("P10 a finished verification opens the original snapshot from home and history without a post",async({page})=>{
  const writes=await setup(page);
  // A click can complete before the login response is committed. Reload only after
  // the authenticated project is visible, then exercise both read-only entries.
  await expect(page.locator(".breadcrumb")).toContainText("当前项目");
  const job={id:"result-scope",type:"verify_scope",status:"SUCCEEDED",updatedAt:"2026-11-12T00:00:00Z",input:{topic:"进展复核"}};
  await page.route("**/projects/A/tasks",route=>route.fulfill({json:[job]}));
  let reads=0;
  await page.route("**/projects/A/runs/result-scope*",route=>{
    ++reads;
    return route.fulfill({json:{...job,runId:job.id,scopeId:"snapshot",stage:"SCOPE_READY",
      versions:[],origins:[],decisions:[],scopeValid:true}});
  });
  await page.reload();
  await button(page,"科研工作台").click();
  await button(page.getByTestId("recent-work"),"查看核验结果").click({timeout:6500});
  await expect(page.locator(".breadcrumb")).toContainText("引用与前沿");
  await expect.poll(()=>reads).toBeGreaterThan(0);
  await button(page,"成果与历史").click();
  await page.locator('[data-entry="run/result-scope"]').click();
  const first=reads;
  await button(page,"查看核验快照").click();
  await expect.poll(()=>reads).toBeGreaterThan(first);
  expect(writes.filter(x=>!x.endsWith("/visit"))).toEqual([]);
});
test("P10 account and project switching remain reachable on a short desktop and a phone",async({page})=>{
  await setup(page);
  for(const [width,height] of [[1280,720],[375,667]]){
    await page.setViewportSize({width,height});
    const logout=page.getByTitle("退出登录");
    await expect(logout).toBeInViewport({ratio:1});
    await button(page,"成果与历史").click();
    await expect(page.getByTestId("history-library")).toBeVisible();
    await expect(logout).toBeInViewport({ratio:1});
    await expect(page.locator(width>850?".project-switcher":"select[aria-label='切换研究项目']")).toBeVisible();
    await expect.poll(()=>page.evaluate(()=>document.documentElement.scrollWidth-innerWidth)).toBe(0);
  }
});
