/** 编排界面首次使用步骤引导（driver.js 聚光灯导览）；「不再提示」按浏览器 localStorage 持久化。 */
import { driver } from 'driver.js'
import 'driver.js/dist/driver.css'

const KEY = 'datacraft.orch.guide.dismissed'
export const guideDismissed = () => { try { return localStorage.getItem(KEY) === '1' } catch { return false } }
export const dismissGuide = () => { try { localStorage.setItem(KEY, '1') } catch { /* 隐私模式等不可写时忽略 */ } }

export function startOrchGuide() {
  let dontShow = false
  const steps = [
    { popover: { title: '欢迎使用处理任务编排', description: '通过拖拽组件搭建数据处理流程：来源 → 处理 → 目的。下面带你快速认识各个区域。', side: 'over', align: 'center' } },
    { element: '.orch-editor .palette', popover: { title: '① 组件库', description: '按来源 / 处理 / 目的 / 控制分组，可搜索。拖拽或点击组件加入画布；标「待支持」的组件暂未开放。', side: 'right', align: 'start' } },
    { element: '.orch-editor .canvas-wrap', popover: { title: '② 编排画布', description: '拖动节点调整位置；从节点右侧连接点拖到下一节点左侧建立连线。工具栏支持缩放、适应、自动布局与撤销重做。', side: 'over', align: 'center' } },
    { element: '.orch-editor .canvas', popover: { title: '③ 节点配置', description: '点击画布节点，在右侧配置基础参数、重试策略并查看节点日志；关闭配置后画布会自动拓宽。', side: 'over', align: 'center' } },
    { element: '.orch-editor .header-actions', popover: { title: '④ 保存、发布与调度', description: '保存（Ctrl+S）→ 校验 → 发布生成不可变版本；「运行」下拉可执行「试运行（不写目标）」，「定时调度」可配置自动执行计划，「···」内可查看版本历史。', side: 'bottom', align: 'center' } },
    { element: '.orch-editor .console-btn', popover: { title: '⑤ 校验与运行结果', description: '点击顶部“控制台”，查看校验结果、运行日志、节点状态、数据预览和执行路径。', side: 'bottom', align: 'center' } }
  ]
  const instance = driver({
    showProgress: true,
    progressText: '{{current}} / {{total}}',
    nextBtnText: '下一步',
    prevBtnText: '上一步',
    doneBtnText: '开始使用',
    allowClose: true,
    overlayOpacity: 0.55,
    stagePadding: 6,
    stageRadius: 8,
    disableActiveInteraction: true,
    popoverClass: 'orch-guide-popover',
    steps,
    onPopoverRender: (popover) => {
      if (popover.footer.querySelector('.orch-guide-optout')) return
      const label = document.createElement('label')
      label.className = 'orch-guide-optout'
      const checkbox = document.createElement('input')
      checkbox.type = 'checkbox'
      checkbox.checked = false
      checkbox.addEventListener('change', () => { dontShow = checkbox.checked })
      label.appendChild(checkbox)
      label.appendChild(document.createTextNode(' 我已熟悉，跳过引导'))
      popover.footer.insertBefore(label, popover.footer.firstChild)
    },
    onNextClick: () => {
      if (dontShow) { instance.destroy(); return false }
      return true
    },
    onDestroyed: () => { if (dontShow) dismissGuide() }
  })
  instance.drive()
  return instance
}