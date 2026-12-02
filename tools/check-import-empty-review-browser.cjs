// Production Vue bundle + real File/XHR flow; every API request stays in browser fixtures.
const assert = require('node:assert/strict');
const fs = require('node:fs/promises'), path = require('node:path'), http = require('node:http');
const {chromium} = require('../frontend/node_modules/playwright');
const root = path.resolve(__dirname,'..'), dist = path.join(root,'frontend/dist');
const out = process.env.LINEAGE_TEST_OUTPUT;
const server = http.createServer(async(req,res)=>{
  try {
    const file=path.resolve(dist,'.'+(req.url==='/'?'/index.html':req.url.split('?')[0]));
    assert.ok(file.startsWith(dist+path.sep));
    res.setHeader('Content-Type',({'.html':'text/html;charset=utf-8','.js':'text/javascript','.css':'text/css'})[path.extname(file)]||'application/octet-stream');
    res.end(await fs.readFile(file));
  } catch {res.writeHead(404);res.end();}
});
(async()=>{
  await fs.mkdir(out,{recursive:true});
  await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
  const browser=await chromium.launch({headless:true,executablePath:process.env.LINEAGE_BROWSER_PATH});
  const reports=[];
  try {
    for (const [action,label] of [['add','全部新增独立来源'],['update','批量更新唯一匹配项'],['skip','全部跳过本次同名文件']]) {
      const context=await browser.newContext({viewport:{width:1400,height:1100}});
      await context.addInitScript(()=>{
        const descriptor=Object.getOwnPropertyDescriptor(File.prototype,'lastModified');
        let modified=1794045656766;
        Object.defineProperty(File.prototype,'lastModified',{get(){return this.size===0?modified++:descriptor.get.call(this);}});
      });
      const page=await context.newPage();
      const calls=[],errors=[],polls=new Map(),choices=new Map();
      let session,preview=0,reviewing=false;
      page.on('pageerror',e=>errors.push(e.message));
      await page.route('**/lineage-service/**',async route=>{
        const request=route.request(),url=new URL(request.url()),api=url.pathname.slice('/lineage-service/'.length);
        let body=request.method()==='POST'?request.postDataJSON():null,result;
        calls.push({api,method:request.method()});
        if(api==='stats')result={documents:0,tables:0,columns:0,relations:0,external_tables:0,external_columns:0,namespaces:[],issues:0,issue_counts:{}};
        else if(api==='catalogs/metadata')result={enabled:false,version:24,applications:{}};
        else if(api==='lines')result={items:[{id:'ybt',name:'YBT'}]};
        else if(api==='nodes')result={items:[],total:0,offset:0,limit:40};
        else if(api==='import-limits')result={max_files:5000,max_batch_bytes:536870912,max_file_bytes:67108864};
        else if(api==='import-sessions') {
          assert.equal(session,undefined,'Review must not create a second upload session');
          session={id:'retained-upload',status:'uploading',line:'ybt',total:body.documents.length,uploaded:0,
            total_bytes:body.documents.reduce((n,f)=>n+f.size,0),uploaded_bytes:0,
            files:body.documents.map((file,index)=>({...file,index,uploaded:false,
              // Exercise sessions created before the fix with a nonzero empty-file timestamp.
              last_modified:file.size===0?1794045510798:file.last_modified}))};
          result=session;
        } else if(api==='import-sessions/retained-upload') {
          assert.notEqual(request.method(),'DELETE','The original session must not be cancelled');result=session;
        } else if(api.startsWith('import-sessions/retained-upload/files/')) {
          assert.equal(reviewing,false,'Review must not send any file again');
          const file=session.files[Number(api.split('/').at(-1))];file.uploaded=true;
          session.uploaded++;session.uploaded_bytes+=file.size;result={index:file.index,uploaded:true};
        } else if(api==='import-sessions/retained-upload/submit') {
          const dry=url.searchParams.get('dryRun')==='true',id=dry?'preview-'+(++preview):'commit';
          choices.set(id,body.decisions);result={id};
        } else if(api.startsWith('import-jobs/')) {
          const id=api.split('/').at(-1),dry=id.startsWith('preview'),count=polls.get(id)||0;
          polls.set(id,count+1);
          const conflicts=dry&&!choices.get(id).length;
          result={id,status:reviewing&&count===0?'running':'succeeded',phase:reviewing&&count===0?'queued':'complete',
            dry_run:dry,total:2,processed:2,result:{added:action==='add'?1:0,updated:action==='update'?1:0,unchanged:0,
              graph_rebuilt:true,stats:{documents:1},issues:conflicts?[{code:'IMPORT_NAME_CONFLICT',data:{files:[{
                filename:'job.json',incoming_hash:'incoming',derivations:1,candidates:[{id:'existing',hash:'stored',filename:'job.json',derivations:1}]
              }]}}]:[]}};
          if(result.status==='succeeded')session.status=dry?'validated':'succeeded';
        } else throw new Error('Unexpected fixture request: '+request.method()+' '+api);
        await route.fulfill({contentType:'application/json',body:JSON.stringify({code:'0',msg:'success',result})});
      });
      await page.goto('http://127.0.0.1:'+server.address().port+'/');
      await page.locator('#import-open').click();
      await page.locator('#import-line').selectOption('ybt');
      await page.locator('#file-input').setInputFiles([
        {name:'job.json',mimeType:'application/json',buffer:Buffer.from('{}')},
        {name:'empty.json',mimeType:'application/json',buffer:Buffer.alloc(0)},
      ]);
      await page.locator('#import-files').click();
      await page.locator('#import-conflicts').waitFor({state:'visible'});
      await page.waitForFunction(()=>!document.querySelector('#import-files').disabled);
      const uploadsBefore=calls.filter(x=>x.method==='PUT').length;assert.equal(uploadsBefore,2);
      await page.getByRole('button',{name:label,exact:true}).click();
      assert.equal(calls.filter(x=>x.method==='PUT').length,uploadsBefore,'Choosing an action must not upload');
      reviewing=true;
      await page.evaluate(()=>{
        window.reviewPhases=[];
        new MutationObserver(()=>{
          const panel=document.querySelector('#import-progress'),upload=document.querySelector('#import-steps li');
          window.reviewPhases.push({phase:panel.dataset.phase,uploadDone:upload.classList.contains('done'),uploadActive:upload.classList.contains('active')});
        }).observe(document.querySelector('#import-progress'),{attributes:true,attributeFilter:['data-phase']});
      });
      await page.locator('#import-files').click();
      await page.waitForFunction(()=>document.querySelector('#import-progress-title').textContent==='导入完成');
      const phases=await page.evaluate(()=>window.reviewPhases);
      assert.ok(phases.length>0);
      assert.ok(phases.every(x=>!['preparing','uploading'].includes(x.phase)&&x.uploadDone&&!x.uploadActive));
      assert.equal(calls.filter(x=>x.api==='import-sessions'&&x.method==='POST').length,1);
      assert.equal(calls.filter(x=>x.method==='PUT').length,2);
      assert.equal(calls.filter(x=>x.method==='DELETE').length,0);
      assert.equal(choices.get('commit')[0].action,action);
      assert.deepEqual(errors,[]);
      await page.screenshot({path:path.join(out,'empty-review-'+action+'.png'),fullPage:true});
      reports.push({action,sessionCreates:1,totalUploads:2,reuploadedFiles:0,cancelledSessions:0,phases,errors});
      await context.close();
    }
    await fs.writeFile(path.join(out,'empty-review-browser.json'),JSON.stringify({verified:true,databaseWrites:false,cases:reports},null,2));
    console.log('PASS: compiled Vue browser add/update/skip reuses the session with a changing empty-file timestamp; no reupload or progress reset');
  } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;}).finally(()=>server.close());
