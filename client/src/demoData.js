export const DEMO_ITEM = {
  id: 1001,
  filename: '建筑摄影：光影与构图.mp4',
  status: 'COMPLETED',
  coverUrl: '/demo-architecture.webp',
  durationSeconds: 1104,
  uploadTime: '2026-07-10T14:30:00',
  transcriptText: '观察阳光照在弧形墙面上的角度。从侧面打光，墙体的厚度就显出来了。\n\n让阴影沿着墙角延伸，分开两个立面。\n\n再看台阶，沿着它的边缘，把视线引向远处的人物。'
}

export const DEMO_LIBRARY = [
  DEMO_ITEM,
  { id: 1002, filename: '产品周会 · 第 2 周.mp4', status: 'PROCESSING', durationSeconds: 2768, uploadTime: '2026-07-09T16:15:00' },
  { id: 1003, filename: '二叉树遍历.mp4', status: 'COMPLETED', durationSeconds: 1956, uploadTime: '2026-07-08T11:30:00',
    transcriptText: '前序遍历先访问根节点，接着访问左子树和右子树。迭代时需要用栈保存待访问的节点。' }
]

export const DEMO_PLAN = {
  understoodGoal: '整理课程要点与拍摄方法，标注原片时间',
  tasks: ['定位课程主题', '对照语音与画面中的示例', '核验引用，整理复习建议']
}

export const DEMO_TRACE = {
  stageDurationMs: { VIDEO_CONTEXT: 12840, RETRIEVAL: 860, PLANNER: 1150, EXECUTOR: 3420, CRITIC: 1260 }
}

export const DEMO_EVALUATION = {
  structuredValid: true,
  evidenceSupportRate: 0.92,
  criticPassed: true
}

const photo = {
  evidence: [
    { timestampMs: 125000, source: 'ASR', claim: '侧光下的体积感', content: '从侧面打光，墙体的厚度就显出来了。' },
    { timestampMs: 128000, source: 'OCR', claim: '寻找明暗交界', content: '让阴影沿着墙角延伸，分开两个立面。' },
    { timestampMs: 522000, source: 'ASR', claim: '利用引导线', content: '沿着台阶的边缘，把视线引向人物。' }
  ],
  chapters: [
    { seconds: 0, title: '开场' }, { seconds: 125, title: '光线与体积' },
    { seconds: 522, title: '画面引导线' }, { seconds: 842, title: '实拍练习' }
  ],
  summary: '斜侧光拉开亮部与暗部的层次，台阶从画面下方延伸到左上方，把视线带向人物。',
  exercise: '选同一处墙角，在正午和日落前各拍一张，比较明暗交界线的位置。',
  answer: '先观察墙角的阴影，保留受光和背光两个立面 [02:08]。再让台阶的边缘指向人物，利用它形成引导线 [08:42]。'
}

const tree = {
  evidence: [
    { timestampMs: 125000, source: 'ASR', claim: '前序遍历', content: '先访问根节点，再访问左子树和右子树。' },
    { timestampMs: 128000, source: 'OCR', claim: '访问顺序', content: '根节点 → 左子树 → 右子树' },
    { timestampMs: 522000, source: 'ASR+OCR', claim: '显式栈', content: '先把右子树入栈，再放入左子树。' }
  ],
  summary: '前序遍历按根、左、右访问节点。迭代实现通过栈显式维护访问顺序。',
  exercise: '在同一棵树上对照递归与迭代实现。',
  answer: '前序遍历先根后左右 [02:08]。栈遵循后进先出，所以先放入右子树 [08:42]。'
}

export function demoLesson(id) {
  return id === DEMO_ITEM.id ? photo : tree
}

// Only the offline, explicitly labelled demo uses a simulated audio envelope.
export const DEMO_WAVEFORM = Array.from({ length: 2048 }, (_, i) =>
  Math.round((52 + 23 * Math.sin(i * .067) + 16 * Math.cos(i * .117)) * (.7 + .3 * Math.sin(i * 2.4))))
