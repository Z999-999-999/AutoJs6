/**
 * AutoJs6 二开项目脚本 API 类型声明（草案）
 * OCR / YOLO / HID 内置接口，供编辑器补全与文档生成使用。
 */

type Backend = "auto" | "cpu" | "vulkan";
type BindCpu = "ALL" | "BIG" | "LITTLE";

interface Point {
  x: number;
  y: number;
}

/* ---------------- OCR ---------------- */

interface OcrConfig {
  /** 引擎类型，首版为 PP-OCRv6 NCNN */
  type: "paddleOcrNcnnV6";
  /** 模型档位，默认 small */
  modelTier?: "tiny" | "small" | "medium";
  /** CPU 线程数 */
  numThread?: number;
  /** 图像外接白框，默认 32 */
  padding?: number;
  /** 长边缩放，默认 768，0 表示不缩放 */
  maxSideLen?: number;
  /** 推理后端，默认 auto */
  backend?: Backend;
  /** 外部模型目录，不填用内置模型 */
  modelsDir?: string;
  detName?: string;
  recName?: string;
  keysName?: string;
  /** NCNN FP16，默认 false（参考管线 FP32；部分设备 FP16 会乱码/NaN，真机验证后再开） */
  useFp16?: boolean;
}

interface OcrExtra {
  region?: { x: number; y: number; width: number; height: number };
  minConfidence?: number;
  [key: string]: unknown;
}

interface OcrResultItem {
  label: string;
  confidence: number;
  x: number;
  y: number;
  width: number;
  height: number;
  center: Point;
}

interface OcrInstance {
  initOcr(config: OcrConfig): boolean;
  ocrBitmap(bitmap: unknown, timeout?: number, extra?: OcrExtra): OcrResultItem[];
  ocrImage(image: unknown, timeout?: number, extra?: OcrExtra): OcrResultItem[];
  getErrorMsg(): string | null;
  releaseAll(): boolean;
}

declare const ocr: {
  newOcr(): OcrInstance;
};

/* ---------------- YOLO ---------------- */

interface YoloConfig {
  modelName: string;
  inputSize: number;
  confThreshold: number;
  iouThreshold: number;
  bindCpu: BindCpu;
  /** 1 启用 Vulkan，0 关闭，"auto" 自动选择 */
  useVulkanCompute: 0 | 1 | "auto";
  labels: string[];
  num_thread?: number;
  /** 预处理：letterbox（默认，保比例+灰边）或 stretch（直接拉伸到方形） */
  preprocess?: "letterbox" | "stretch";
  /** 通道序：rgb（默认）或 bgr，部分 NCNN 导出/插件用 bgr */
  channelOrder?: "rgb" | "bgr";
  [key: string]: unknown;
}

interface YoloResultItem {
  name: string;
  classId: number;
  confidence: number;
  left: number;
  top: number;
  right: number;
  bottom: number;
  center: Point;
}

interface Yolov8Instance {
  getDefaultConfig(
    modelName: string,
    inputSize: number,
    confThreshold: number,
    iouThreshold: number,
    bindCpu: BindCpu,
    useVulkanCompute: 0 | 1 | "auto",
    labels: string[]
  ): YoloConfig;
  initYoloModel(config: YoloConfig, paramPath: string, binPath: string): boolean;
  detectBitmap(bitmap: unknown, labels?: string[]): YoloResultItem[];
  detectImage(image: unknown, labels?: string[]): YoloResultItem[];
  getErrorMsg(): string | null;
  /** 最近一次原始输出诊断（shape/逐通道范围/top 分数），dets=0 时打日志定位 */
  getLastRawStats(): string;
  release(): boolean;
}

declare const yolov8Api: {
  newYolov8(): Yolov8Instance;
  getDefaultConfig(
    modelName: string,
    inputSize: number,
    confThreshold: number,
    iouThreshold: number,
    bindCpu: BindCpu,
    useVulkanCompute: number,
    labels: string[]
  ): YoloConfig;
  /** 最近创建实例的原始输出诊断（实例方法不可用时的 KSP 绑定兜底路线） */
  getLastRawStats(): string;
};

/* ---------------- HID ---------------- */

interface HidConfig {
  transport: "ble" | "usb" | "network";
  /** BLE 设备名，空表示用设置中保存的设备 */
  deviceName?: string;
  /** 网络主控地址，transport=network 时使用 */
  centerUrl?: string;
  /** 面板 WS token（默认生成并持久化，关了 token 才可空） */
  token?: string;
  timeout?: number;
}

interface HidTouchPoint {
  /** 0 按下，1 弹起，2 移动 */
  action: 0 | 1 | 2;
  x: number;
  y: number;
  /** 手指编号，从 1 起 */
  pointer: number;
  /** 该动作延迟毫秒 */
  delay: number;
}

interface HidEventApi {
  /** 不传参时使用抽屉「HID 连接」保存的设置 / 打包预设 */
  init(config?: HidConfig): boolean;
  isConnected(): boolean;
  close(): boolean;
  getErrorMsg(): string | null;
  /** 坐标微调（像素偏移），连接中立即生效 */
  setOffset(offsetX: number, offsetY: number): boolean;
  /** 释放全部触摸点与按键 */
  stopAll(): boolean;

  clickPoint(x: number, y: number): boolean;
  doubleClickPoint(x: number, y: number): boolean;
  press(x: number, y: number, delay: number): boolean;
  swipe(x1: number, y1: number, x2: number, y2: number, duration: number): boolean;
  multiTouch(points: HidTouchPoint[], timeout: number): boolean;
  touchDown(x: number, y: number): boolean;
  touchMove(x: number, y: number): boolean;
  touchUp(x: number, y: number): boolean;

  home(): boolean;
  back(): boolean;
  recents(): boolean;
  openNotification(): boolean;

  keyPress(modifier: string, keyCode: number): boolean;
  keyPressChar(modifier: string, char: string): boolean;

  /* 兼容别名 */
  setHidCenter(url: string): boolean;
  initUsbDevice(): boolean;
  closeUsbDevice(): boolean;
  initUsbDeviceByUsb(): boolean;
  clickPointByUsb(x: number, y: number): boolean;
  doubleClickPointByUsb(x: number, y: number): boolean;
  pressByUsb(x: number, y: number, delay: number): boolean;
  swipeByUsb(x1: number, y1: number, x2: number, y2: number, duration: number): boolean;
  multiTouchByUsb(points: HidTouchPoint[], timeout: number): boolean;
  homeByUsb(): boolean;
  backByUsb(): boolean;
  recentAppsByUsb(): boolean;
  openNotificationByUsb(): boolean;
}

declare const hidEvent: HidEventApi;

interface BleEventApi extends HidEventApi {
  startConnect(deviceName: string, autoReconnect: boolean, timeout: number): boolean;
  stopConnect(): boolean;
  doubleClick(x: number, y: number, interval: number): boolean;
}

declare const bleEvent: BleEventApi;

/* ---------------- 功能勾选 ---------------- */

declare const features: {
  isAvailable(feature: "ocr" | "yolo" | "hid"): boolean;
  /**
   * HID transports packaged in this build (packaging-time
   * hid.transports selection), canonical order; empty when HID is not
   * packaged. hidEvent.init with an unpackaged transport fails with
   * HID_TRANSPORT_NOT_INCLUDED.
   */
  hidTransports(): Array<"ble" | "usb" | "network">;
};

/* ---------------- 内置双模式输入法（默认内置，无需勾选） ---------------- */

interface ImeApi {
  /** true = 脚本模式（不弹键盘），false = 正常模式（简单拼音键盘）。脚本停止自动恢复。 */
  setScriptMode(enabled: boolean): boolean;
  isScriptMode(): boolean;
  /** AutoJs6 输入法是否为系统默认输入法（首次需开启并设为默认一次）。 */
  isDefaultIme(): boolean;
  /** 直接输入文本到焦点输入框（commitText，不走剪贴板）。 */
  inputText(text: string): boolean;
  /** 发送：优先编辑器动作（发送/搜索/完成），回退回车键。 */
  pressEnter(): boolean;
  pressDelete(): boolean;
  pressBackspace(): boolean;
  /** 通用按键（Android KeyEvent keyCode，如 66 回车、67 删除）。 */
  pressKey(keyCode: number): boolean;
  clearText(): boolean;
  getErrorMsg(): string | null;
}

declare const ime: ImeApi;
