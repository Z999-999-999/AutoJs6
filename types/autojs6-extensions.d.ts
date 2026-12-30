/**
 * AutoJs6 二开项目脚本 API 类型声明
 * OCR / YOLO / HID / IME / features 内置接口，供编辑器补全使用。
 * 逐方法参数/默认值/错误码见 docs/ocr-yolo-hid/SCRIPT-API-SPEC.md。
 * 注意：ocr 全局的上游表面（recognizeText/detect/summary/tap/mode）
 * 不在此声明，这里只有新增的 ocr.newOcr()。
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
  /**
   * 推理后端。真机定版口径 "cpu"（Vulkan opt-in）；注意未传/非法时
   * 当前实现回退 "auto"（SCRIPT-API-SPEC §7 清单第 1 条），请显式传。
   */
  backend?: Backend;
  /** 外部模型目录，不填用内置模型 */
  modelsDir?: string;
  detName?: string;
  recName?: string;
  keysName?: string;
  /** NCNN FP16，默认 false（参考管线 FP32；部分设备 FP16 会乱码/NaN，真机验证后再开） */
  useFp16?: boolean;
  /** DBNet 二值化阈值，默认 0.2 */
  detThreshold?: number;
  /** 框内平均概率下限，默认 0.45 */
  boxThreshold?: number;
  /** 扩框比，默认 1.4 */
  unclipRatio?: number;
  /** 结果置信度下限，默认 0.5（extra.minConfidence 可覆盖） */
  dropScore?: number;
  /** 识别输入高，默认 48 */
  recHeight?: number;
  /** 识别输入宽上限，默认 1600 */
  recMaxWidth?: number;
  /** rec 模型末层已带 softmax 时 true，默认 false */
  recOutputIsProbability?: boolean;
  /** NCNN blob 名，默认 in0/out0 */
  detInputName?: string;
  detOutputName?: string;
  recInputName?: string;
  recOutputName?: string;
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
  /** 不传 config 用默认配置（backend 实际回退 auto，见 OcrConfig.backend 注） */
  initOcr(config?: OcrConfig): boolean;
  /** timeout 默认 20000ms，<=0 不限时；超时返回部分结果 + OCR_TIMEOUT */
  ocrBitmap(bitmap: unknown, timeout?: number, extra?: OcrExtra): OcrResultItem[];
  /** ocrBitmap 别名 */
  ocrImage(image: unknown, timeout?: number, extra?: OcrExtra): OcrResultItem[];
  isInitialized(): boolean;
  getErrorMsg(): string | null;
  releaseAll(): boolean;
  /** releaseAll 别名 */
  release(): boolean;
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
  /** 实际配置键：1 启用 Vulkan，0 关闭，"auto" 自动选择（实例版 getDefaultConfig 生成） */
  useVulkan: 0 | 1 | "auto";
  /** 旧拼写别名，解析时亦可（useVulkan 优先）；生成对象里没有此键 */
  useVulkanCompute?: 0 | 1 | "auto";
  labels: string[];
  /** 模型路径回退：initYoloModel 路径参数为空时用 */
  paramPath?: string;
  binPath?: string;
  num_thread?: number;
  /** 预处理：letterbox（默认，保比例+灰边）或 stretch（直接拉伸到方形） */
  preprocess?: "letterbox" | "stretch";
  /** 通道序：rgb（默认）或 bgr，部分 NCNN 导出/插件用 bgr */
  channelOrder?: "rgb" | "bgr";
  [key: string]: unknown;
}

interface YoloResultItem {
  name: string;
  /** name 的别名 */
  label: string;
  classId: number;
  confidence: number;
  left: number;
  top: number;
  right: number;
  bottom: number;
  width: number;
  height: number;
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
  /** 另加可选 SHA-256 期望值（null 跳过校验） */
  initYoloModel(
    config: YoloConfig,
    paramPath: string,
    binPath: string,
    expectedParamSha256: string | null,
    expectedBinSha256: string | null
  ): boolean;
  /** labels 只保留这些类别，缺省/[] 全部返回 */
  detectBitmap(bitmap: unknown, labels?: string[]): YoloResultItem[];
  /** detectBitmap 别名 */
  detectImage(image: unknown, labels?: string[]): YoloResultItem[];
  isInitialized(): boolean;
  getErrorMsg(): string | null;
  /** 最近一次原始输出诊断（shape/逐通道范围/top 分数），dets=0 时打日志定位 */
  getLastRawStats(): string;
  release(): boolean;
  /** release 别名 */
  releaseAll(): boolean;
}

declare const yolov8Api: {
  newYolov8(): Yolov8Instance;
  /**
   * 全局版：useVulkan 仅收整数 0/1，返回对象不含
   * num_thread/preprocess/channelOrder（与实例版一致）。
   */
  getDefaultConfig(
    modelName: string,
    inputSize: number,
    confThreshold: number,
    iouThreshold: number,
    bindCpu: BindCpu,
    useVulkan: number,
    labels: string[]
  ): YoloConfig;
  /** 最近创建实例的原始输出诊断（实例方法不可用时的 KSP 绑定兜底路线） */
  getLastRawStats(): string;
};

/* ---------------- HID ---------------- */

interface HidConfig {
  /**
   * 通道。hidEvent.init 合并优先级：脚本 > 抽屉设置 > 打包预设 > "usb"；
   * 脚本里空字符串字段视为未写。bleEvent.init 强制 "ble" 且不走合并。
   */
  transport?: "ble" | "usb" | "network";
  /** BLE 广播名或 MAC，空表示默认名 autojs-hid-ble */
  deviceName?: string;
  /** 网络主控地址 ws:// 或 wss://，transport=network 时使用 */
  centerUrl?: string;
  /** 面板 WS token（默认生成并持久化，关了 token 才可空） */
  token?: string;
  /** 连接超时毫秒，默认 15000 */
  timeout?: number;
  /** 已建立连接断开后自动重连（network/ble），默认 true */
  autoReconnect?: boolean;
  /** 坐标微调像素偏移，默认用持久化的 setOffset 值 */
  offsetX?: number;
  offsetY?: number;
  /** 一般不要传：默认自动上报真实分辨率/旋转 */
  screenWidth?: number;
  screenHeight?: number;
  orientation?: number;
  /** 一般不要传：默认自动生成设备标识 */
  deviceId?: string;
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

  /** keyCode 为 HID keyboard usage id（不是 Android KeyEvent 码） */
  keyPress(modifier: string, keyCode: number): boolean;
  /** char 单字符；空字符串 HID_INVALID_ARGUMENT */
  keyPressChar(modifier: string, char: string): boolean;

  /* 兼容别名（旧式 init 不走设置合并，见 SCRIPT-API-SPEC §4.2） */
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

/**
 * bleEvent 表面比 hidEvent 小：没有 setOffset/setHidCenter/*ByUsb，
 * init 无无参版且不走设置合并（transport 强制 ble）。
 */
interface BleEventApi {
  startConnect(deviceName: string, autoReconnect: boolean, timeout: number): boolean;
  stopConnect(): boolean;
  isConnected(): boolean;
  getErrorMsg(): string | null;
  init(): boolean;
  init(config: HidConfig): boolean;
  close(): boolean;
  setOffset(offsetX: number, offsetY: number): boolean;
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
  clickPoint(x: number, y: number): boolean;
  doubleClickPoint(x: number, y: number): boolean;
  /** 旧式双击；interval 当前被忽略 */
  doubleClick(x: number, y: number, interval: number): boolean;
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
  stopAll(): boolean;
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
  /**
   * true = 脚本模式（不弹键盘），false = 正常模式（内置语燕键盘，
   * ime.* 接口不变）。脚本停止自动恢复。未设为默认输入法时开启
   * 返回 false，getErrorMsg() 给 IME_NOT_DEFAULT；关闭始终成功。
   * 先查 isDefaultIme() 并检查返回值。
   */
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

/** 云控任务信息（EC 风格 getTaskInfo 返回值）。 */
interface CloudTaskInfo {
    taskId: string;
    /** 任务名称（task.assign.name），任务外为空字符串。 */
    name: string;
    deviceId: string;
    params: Record<string, unknown>;
}

interface CloudApi {
    /** 下发参数快照，任务外为 {}。 */
    readonly params: Record<string, unknown>;
    readonly taskId: string;
    readonly deviceId: string;
    /** EC 风格任务信息一次取齐，任务外各字段读空、永不抛错。 */
    getTaskInfo(): CloudTaskInfo;
    isInTask(): boolean;
    reportProgress(progress: number, message?: string): void;
    heartbeat(): void;
    log(text: string): void;
    isCancelled(): boolean;
}

declare const cloud: CloudApi;
