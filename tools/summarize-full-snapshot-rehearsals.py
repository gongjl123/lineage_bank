"""Summarize only successful, output-verified pairs; no capacity recommendations."""
import csv
import json
from pathlib import Path


def main():
    repo=Path(__file__).resolve().parent.parent
    root=repo/"var/full-snapshot-p5-20261104"
    labels={"none":"全量重传，内容不变","partial":"全量提交，20 份变化","full":"全量提交，1,556 份变化（保留拓扑）"}
    rows=[]
    for name,label in labels.items():
        report=json.loads((root/(name+"-comparison.json")).read_text(encoding="utf-8"))
        assert report["verified"] and all(item["verified"] for item in report["tables"].values())
        c=report["comparison"]
        rows.append({"case":name,"label":label,"heap":"3g",**c})
    summary={"verified":True,"scope":"staged-input component import through publication; Windows SQLite mirror, not Docker or commercial GaussDB capacity",
             "documents":1556,"jvm":"-Xms256m -Xmx3g","windowsOwnedFileFlushSeconds":2,
             "workload":"All source paths and matching logic keys renamed; topology preserved. No-source files change script name.",
             "candidate":"workspace-v2.jar","candidateSha256":"bccd482d3437c6cc0b9eabd8e3d38bd218bdfded61673121d9b22d05cc85423e",
             "cases":rows,"userRuntimeChanged":False,"oldImplementationRemoved":False}
    (root/"memory-comparison-summary.json").write_text(json.dumps(summary,ensure_ascii=False,indent=2),encoding="utf-8")
    with (root/"导入峰值对比.csv").open("w",encoding="utf-8-sig",newline="") as stream:
        writer=csv.writer(stream)
        writer.writerow(["场景","旧堆峰值MiB","新堆峰值MiB","堆降低%","旧RSS峰值MiB","新RSS峰值MiB","RSS降低%","旧耗时秒","新耗时秒","新工作区GiB"])
        for c in rows:
            writer.writerow([c["label"],round(c["oldHeapPeak"]/2**20,2),round(c["newHeapPeak"]/2**20,2),round(c["heapReductionPercent"],2),
                             round(c["oldRssPeak"]/2**20,2),round(c["newRssPeak"]/2**20,2),round(c["rssReductionPercent"],2),
                             round(c["oldImportSeconds"],2),round(c["newImportSeconds"],2),round(c["newWorkspaceDiskPeak"]/2**30,3)])
    doc=repo/"docs/全量快照导入有界内存实施记录.md"
    text=doc.read_text(encoding="utf-8")
    text=text.replace("前 20 份变化的配对仍在运行。","前 20 份变化的配对也已完成，见下方三类结果汇总。")
    marker="\n## 四、三类配对结果汇总\n"
    text=text.split(marker)[0]+marker+"\n三类完整配对、全部输入摘要及十类表的语义摘要均通过。各组依次运行，使用同一数据镜像、JVM 和 Windows 文件刷盘策略。\n\n"
    text+="| 场景 | 旧/新堆峰值 MiB | 堆降低 | 旧/新 RSS 峰值 MiB | 旧/新导入秒 |\n| --- | --- | --- | --- | --- |\n"
    for c in rows:
        text+=f'| {c["label"]} | {c["oldHeapPeak"]/2**20:.0f} / {c["newHeapPeak"]/2**20:.0f} | {c["heapReductionPercent"]:.1f}% | {c["oldRssPeak"]/2**20:.0f} / {c["newRssPeak"]/2**20:.0f} | {c["oldImportSeconds"]:.2f} / {c["newImportSeconds"]:.2f} |\n'
    text+="\n原始 JSON 合计约 141.61 MiB。峰值为 20 ms 堆采样与 GC 前记录的较大值，RSS 采用进程采样及操作系统记录峰值。后台并发统计读取参与测量；验证器在发布后另行计算摘要，不承担业务计算。\n\n"
    text+="当前数据下工作区减少导入峰值，代价是更长的构图/写库时间与临时磁盘，少量变化仍重建全局派生结果。源码保留 legacy 默认值和旧模式，未切换用户实例，P5 目标环境/替换流程及 P6 清理仍未完成。没有由这些数字推导生产 JVM 或容器限额。\n"
    doc.write_text(text,encoding="utf-8")
    plan=repo/"docs/血缘按需查询改造实施计划.md"
    p=plan.read_text(encoding="utf-8")
    p=p.replace("完整变更配对及十类表语义核对通过；不变重传、前 20 份变化两类补测中，不使用中止样本计算百分比",
                "三类完整配对、输入摘要及十类表语义核对均通过；本地峰值对比已记录，目标环境容量/吞吐继续待验收")
    plan.write_text(p,encoding="utf-8")
    print(json.dumps({"verified":True,"cases":[{"case":c["case"],"heapReductionPercent":c["heapReductionPercent"],"newImportSeconds":c["newImportSeconds"]} for c in rows]}))


if __name__=="__main__":main()
