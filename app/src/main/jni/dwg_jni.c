/* JNI 封装：调用 LibreDWG 的 dwg2dxf 实现，把 DWG 转换为 DXF 文件。
 * dwg2dxf.c 编译时通过 -Dmain=dwg2dxf_main 改名，避免与库冲突。
 *
 * v1.28.1 修复「第二次打开 DWG 就失败」：
 *   dwg2dxf_main 源自命令行 main，内部用 getopt_long 解析参数，依赖 libc 全局
 *   变量 optind。第一次调用后 optind 停在末尾（如 4）；第二次调用时 getopt 从
 *   错误位置解析，filename_in 变成错值，转换静默失败，且污染是进程级永久的
 *   ——于是回头打开第一个原本能开的文件也失败，与用户现象完全吻合。
 *   修复：每次调用 dwg2dxf_main 前把 optind 重置为 0（POSIX 规定的 getopt
 *   全量重新初始化写法，bionic/glibc 均支持）。同时用互斥锁把
 *   「重置 + 转换」整体串行化，避免线程池并发调用时的 optind 竞态。
 */
#include <jni.h>
#include <string.h>
#include <pthread.h>

extern int dwg2dxf_main (int argc, char **argv);

/* getopt 的内部游标，定义在 libc 中；置 0 触发 getopt_long 重新初始化。 */
extern int optind;

/* 串行化所有 DWG 转换：optind 是进程级全局，不能并发访问。 */
static pthread_mutex_t s_dwg_lock = PTHREAD_MUTEX_INITIALIZER;

JNIEXPORT jint JNICALL
Java_com_workbuddy_cadviewer_DwgParser_nativeToDxf (JNIEnv *env, jclass cls,
                                                    jstring jsrc, jstring jdst)
{
  const char *src = (*env)->GetStringUTFChars (env, jsrc, NULL);
  const char *dst = (*env)->GetStringUTFChars (env, jdst, NULL);
  if (!src || !dst)
    {
      if (src) (*env)->ReleaseStringUTFChars (env, jsrc, src);
      if (dst) (*env)->ReleaseStringUTFChars (env, jdst, dst);
      return 2;
    }

  char *argv[5];
  argv[0] = (char *)"dwg2dxf";
  argv[1] = (char *)"-y"; /* 覆盖输出（目标是私有临时文件，安全） */
  argv[2] = (char *)"-o";
  argv[3] = (char *)dst;
  argv[4] = (char *)src;

  pthread_mutex_lock (&s_dwg_lock);
  /* 关键：重置 getopt 全局状态，否则第 2 次起参数解析错位、转换静默失败。 */
  optind = 0;
  int rc = dwg2dxf_main (5, argv);
  pthread_mutex_unlock (&s_dwg_lock);

  (*env)->ReleaseStringUTFChars (env, jsrc, src);
  (*env)->ReleaseStringUTFChars (env, jdst, dst);
  return rc;
}
