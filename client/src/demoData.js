export const DEMO_ITEM = {
  id: 1001,
  filename: '建筑摄影：光影与构图.mp4',
  status: 'COMPLETED',
  coverUrl: '/demo-architecture.webp',
  durationSeconds: 1104,
  uploadTime: '2026-07-10T14:30:00'
}

export const DEMO_LIBRARY = [
  DEMO_ITEM,
  { id: 1002, filename: '产品周会 · 第 2 周.mp4', status: 'PROCESSING', durationSeconds: 2768, uploadTime: '2026-07-09T16:15:00' },
  { id: 1003, filename: '二叉树遍历.mp4', status: 'COMPLETED', durationSeconds: 1956, uploadTime: '2026-07-08T11:30:00' }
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
  transcript: [
    { startMs: 4200, endMs: 8600, text: '今天我们用一面弧形墙，练习观察光线的方向。' },
    { startMs: 58100, endMs: 63600, text: '先别急着按快门，沿着墙走几步，看看阴影怎么变化。' },
    { startMs: 120500, endMs: 124800, text: '观察阳光照在弧形墙面上的角度。' },
    { startMs: 125000, endMs: 128000, text: '从侧面打光，墙体的厚度就显出来了。' },
    { startMs: 128000, endMs: 132250, text: '让阴影沿着墙角延伸，分开两个立面。' },
    { startMs: 132650, endMs: 137200, text: '再往左移一点，让亮部和暗部都留在画面里。' },
    { startMs: 520100, endMs: 521800, text: '再看画面左下方的台阶。' },
    { startMs: 522000, endMs: 526900, text: '沿着台阶的边缘，把视线引向人物。' },
    { startMs: 842000, endMs: 848100, text: '最后，选同一处墙角，在正午和日落前各拍一张。' }
  ],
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
  transcript: [
    { startMs: 3000, endMs: 7600, text: '今天以一棵二叉树为例，比较递归和迭代两种实现。' },
    { startMs: 125000, endMs: 128000, text: '前序遍历先访问根节点。' },
    { startMs: 128000, endMs: 132500, text: '接着访问左子树和右子树。' },
    { startMs: 517200, endMs: 521700, text: '迭代时需要用栈保存待访问的节点。' },
    { startMs: 522000, endMs: 526000, text: '先把右子树入栈，再放入左子树。' }
  ],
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
