/*
 * QCGeom.kt
 * QcoreScanKit-Kotlin
 *
 * 2D 几何基础类型与算法：点、四边形、透视单应变换、正交回归直线、多边形 IoU。
 * 等价移植自 iOS QcoreScanKit/Core/Geom/QCGeom.h/.m（Go qcore/internal/geom 的等价迁移），
 * 保持 float64 精度、边界条件与判定阈值一致。
 */
package com.qcorescankit.core.geom

import kotlin.math.*

/** 二维浮点坐标（对应 Go geom.PointF）。 */
data class QCPoint(var x: Double = 0.0, var y: Double = 0.0) {
    constructor(p: QCPoint) : this(p.x, p.y)
}

/** 二维整数像素坐标。 */
data class QCPointI(var x: Int = 0, var y: Int = 0)

/** 四边形，顶点顺序为图像坐标系（Y 向下）顺时针：0=TL, 1=TR, 2=BR, 3=BL。 */
class QCQuad(val p: Array<QCPoint>) {
    constructor(tl: QCPoint, tr: QCPoint, br: QCPoint, bl: QCPoint) : this(arrayOf(tl, tr, br, bl))

    companion object {
        fun zero() = QCQuad(QCPoint(), QCPoint(), QCPoint(), QCPoint())
    }

    fun copy(): QCQuad = QCQuad(Array(4) { QCPoint(p[it]) })

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QCQuad) return false
        return p.contentEquals(other.p)
    }

    override fun hashCode(): Int = p.contentHashCode()
}

/** 轴对齐包围盒。 */
data class QCBBox(
    var minX: Double = 0.0,
    var minY: Double = 0.0,
    var maxX: Double = 0.0,
    var maxY: Double = 0.0
)

/** 透视单应矩阵，行优先 3x3。 */
class QCTransform(val h: DoubleArray = DoubleArray(9)) {
    companion object {
        fun zero() = QCTransform(DoubleArray(9))
    }

    fun copy(): QCTransform = QCTransform(h.copyOf())
}

// ---------------------------------------------------------------------------
// 点运算
// ---------------------------------------------------------------------------

fun qcPointMake(x: Double, y: Double) = QCPoint(x, y)
fun qcPointZero() = QCPoint(0.0, 0.0)
fun qcPointCentered(p: QCPointI) = QCPoint(p.x + 0.5, p.y + 0.5)
fun qcPointToPointI(p: QCPoint) = QCPointI(round(p.x).toInt(), round(p.y).toInt())
fun qcPointAdd(p: QCPoint, o: QCPoint) = QCPoint(p.x + o.x, p.y + o.y)
fun qcPointSub(p: QCPoint, o: QCPoint) = QCPoint(p.x - o.x, p.y - o.y)
fun qcPointMul(p: QCPoint, s: Double) = QCPoint(p.x * s, p.y * s)
fun qcPointDiv(p: QCPoint, s: Double): QCPoint {
    if (s == 0.0) return qcPointZero()
    return QCPoint(p.x / s, p.y / s)
}
fun qcPointDot(p: QCPoint, o: QCPoint) = p.x * o.x + p.y * o.y
fun qcPointCross(p: QCPoint, o: QCPoint) = p.x * o.y - p.y * o.x
fun qcPointLen(p: QCPoint) = hypot(p.x, p.y)
fun qcPointLenSq(p: QCPoint) = p.x * p.x + p.y * p.y
fun qcPointDist(p: QCPoint, o: QCPoint) = hypot(p.x - o.x, p.y - o.y)
fun qcPointDistSq(p: QCPoint, o: QCPoint): Double {
    val dx = p.x - o.x
    val dy = p.y - o.y
    return dx * dx + dy * dy
}
fun qcPointNormalize(p: QCPoint): QCPoint {
    val l = qcPointLen(p)
    if (l == 0.0) return qcPointZero()
    return QCPoint(p.x / l, p.y / l)
}
fun qcPointMidpoint(p: QCPoint, o: QCPoint) = QCPoint((p.x + o.x) * 0.5, (p.y + o.y) * 0.5)
fun qcPointNeg(p: QCPoint) = QCPoint(-p.x, -p.y)

// ---------------------------------------------------------------------------
// 四边形
// ---------------------------------------------------------------------------

fun qcQuadRectangle(w: Double, h: Double, inset: Double) = QCQuad(
    QCPoint(inset, inset), QCPoint(w - inset, inset),
    QCPoint(w - inset, h - inset), QCPoint(inset, h - inset)
)

fun qcQuadBoundingBox(q: QCQuad): QCBBox {
    val b = QCBBox(q.p[0].x, q.p[0].y, q.p[0].x, q.p[0].y)
    for (i in 1..3) {
        b.minX = min(b.minX, q.p[i].x)
        b.maxX = max(b.maxX, q.p[i].x)
        b.minY = min(b.minY, q.p[i].y)
        b.maxY = max(b.maxY, q.p[i].y)
    }
    return b
}

fun qcPolygonSignedArea(pts: Array<QCPoint>, n: Int = pts.size): Double {
    if (n < 3) return 0.0
    var sum = 0.0
    var j = n - 1
    for (i in 0 until n) {
        sum += pts[j].x * pts[i].y - pts[i].x * pts[j].y
        j = i
    }
    return 0.5 * sum
}

fun qcQuadArea(q: QCQuad) = abs(qcPolygonSignedArea(q.p, 4))

fun qcQuadCenter(q: QCQuad) = QCPoint(
    (q.p[0].x + q.p[1].x + q.p[2].x + q.p[3].x) * 0.25,
    (q.p[0].y + q.p[1].y + q.p[2].y + q.p[3].y) * 0.25
)

fun qcQuadContainsPoint(q: QCQuad, p: QCPoint): Boolean {
    var inside = false
    var j = 3
    for (i in 0..3) {
        val yi = q.p[i].y
        val yj = q.p[j].y
        if ((yi > p.y) != (yj > p.y)) {
            val xi = q.p[i].x
            val xj = q.p[j].x
            val xIntersect = (xj - xi) * (p.y - yi) / (yj - yi) + xi
            if (p.x < xIntersect) inside = !inside
        }
        j = i
    }
    return inside
}

/** 将 4 个点按图像坐标系（Y 向下）顺时针排序为 TL, TR, BR, BL。 */
fun qcQuadOrderCornersClockwise(pts: Array<QCPoint>): QCQuad {
    val raw = QCQuad(pts[0], pts[1], pts[2], pts[3])
    val c = qcQuadCenter(raw)
    val items = Array(4) { i -> Pair(pts[i], atan2(pts[i].y - c.y, pts[i].x - c.x)) }.toMutableList()
    if (items[1].second < items[0].second) items.swap(0, 1)
    if (items[3].second < items[2].second) items.swap(2, 3)
    if (items[2].second < items[0].second) items.swap(0, 2)
    if (items[3].second < items[1].second) items.swap(1, 3)
    if (items[2].second < items[1].second) items.swap(1, 2)

    var start = 0
    var bestSum = items[0].first.x + items[0].first.y
    for (i in 1..3) {
        val s = items[i].first.x + items[i].first.y
        if (s < bestSum - 1e-9 ||
            (abs(s - bestSum) <= 1e-9 &&
                (items[i].first.y < items[start].first.y ||
                    (items[i].first.y == items[start].first.y && items[i].first.x < items[start].first.x)))
        ) {
            bestSum = s
            start = i
        }
    }
    return QCQuad(Array(4) { i -> QCPoint(items[(start + i) % 4].first) })
}

private fun <T> MutableList<T>.swap(i: Int, j: Int) {
    val t = this[i]; this[i] = this[j]; this[j] = t
}

// ---------------------------------------------------------------------------
// 多边形 IoU（Sutherland-Hodgman 裁剪 + 鞋带面积）
// ---------------------------------------------------------------------------

private fun segmentsProperlyIntersect(a: QCPoint, b: QCPoint, c: QCPoint, d: QCPoint): Boolean {
    val ab = qcPointSub(b, a)
    val cd = qcPointSub(d, c)
    val c1 = qcPointCross(ab, qcPointSub(c, a))
    val c2 = qcPointCross(ab, qcPointSub(d, a))
    val c3 = qcPointCross(cd, qcPointSub(a, c))
    val c4 = qcPointCross(cd, qcPointSub(b, c))
    return ((c1 > 1e-12 && c2 < -1e-12) || (c1 < -1e-12 && c2 > 1e-12)) &&
        ((c3 > 1e-12 && c4 < -1e-12) || (c3 < -1e-12 && c4 > 1e-12))
}

private fun isSelfIntersectingQuad(q: QCQuad): Boolean =
    segmentsProperlyIntersect(q.p[0], q.p[1], q.p[2], q.p[3]) ||
        segmentsProperlyIntersect(q.p[1], q.p[2], q.p[3], q.p[0])

/** Andrew 单调链凸包（原地），返回点数。 */
private fun convexHullInPlace(pts: Array<QCPoint>, n: Int): Int {
    for (i in 1 until n) {
        val key = pts[i]
        var j = i - 1
        while (j >= 0 && (pts[j].x > key.x || (pts[j].x == key.x && pts[j].y > key.y))) {
            pts[j + 1] = pts[j]
            j--
        }
        pts[j + 1] = key
    }
    var uLen = 0
    for (i in 0 until n) {
        if (uLen == 0 || qcPointDistSq(pts[uLen - 1], pts[i]) > 1e-18) {
            pts[uLen] = pts[i]
            uLen++
        }
    }
    if (uLen < 3) return uLen

    val hull = Array(8) { QCPoint() }
    var hLen = 0
    for (i in 0 until uLen) {
        val p = pts[i]
        while (hLen >= 2 && qcPointCross(qcPointSub(hull[hLen - 1], hull[hLen - 2]), qcPointSub(p, hull[hLen - 2])) <= 0) {
            hLen--
        }
        hull[hLen++] = p
    }
    val lowerLen = hLen + 1
    for (i in uLen - 2 downTo 0) {
        val p = pts[i]
        while (hLen >= lowerLen && qcPointCross(qcPointSub(hull[hLen - 1], hull[hLen - 2]), qcPointSub(p, hull[hLen - 2])) <= 0) {
            hLen--
        }
        hull[hLen++] = p
    }
    hLen--
    for (i in 0 until hLen) pts[i] = hull[i]
    return hLen
}

private data class QuadParts(val polys: Array<Array<QCPoint>>, val lens: IntArray, val count: Int, val area: Double)

private fun clipIntersect(s: QCPoint, e: QCPoint, ds: Double, de: Double): QCPoint {
    val denom = ds - de
    if (abs(denom) < 1e-15) return qcPointMidpoint(s, e)
    val t = ds / denom
    return QCPoint(s.x + t * (e.x - s.x), s.y + t * (e.y - s.y))
}

private fun sutherlandHodgman(
    subject: Array<QCPoint>, nSub: Int, clip: Array<QCPoint>, nClip: Int
): List<QCPoint> {
    if (nSub < 3 || nClip < 3) return emptyList()
    // 退化边与数值误差可能产生超过 8 个顶点的中间裁剪结果，预留足够容量避免越界
    var cur = Array(32) { QCPoint() }
    var nxt = Array(32) { QCPoint() }
    for (i in 0 until nSub) cur[i] = subject[i]
    var nOut = nSub

    for (i in 0 until nClip) {
        if (nOut == 0) return emptyList()
        val a = clip[i]
        val b = clip[(i + 1) % nClip]
        val edge = qcPointSub(b, a)
        val nIn = nOut
        nOut = 0
        var s = cur[nIn - 1]
        var ds = qcPointCross(edge, qcPointSub(s, a))
        var sIn = ds >= -1e-12
        for (k in 0 until nIn) {
            val e = cur[k]
            val de = qcPointCross(edge, qcPointSub(e, a))
            val eIn = de >= -1e-12
            if (eIn) {
                if (!sIn) nxt[nOut++] = clipIntersect(s, e, ds, de)
                nxt[nOut++] = e
            } else if (sIn) {
                nxt[nOut++] = clipIntersect(s, e, ds, de)
            }
            s = e; ds = de; sIn = eIn
        }
        val tmp = cur; cur = nxt; nxt = tmp
    }
    return cur.take(nOut)
}

private fun decomposeQuad(q: QCQuad): QuadParts {
    val emptyPoly = arrayOf(QCPoint(), QCPoint(), QCPoint(), QCPoint())
    if (isSelfIntersectingQuad(q)) {
        val hullBuf = Array(4) { QCPoint(q.p[it]) }
        val n = convexHullInPlace(hullBuf, 4)
        if (n < 3) return QuadParts(arrayOf(emptyPoly), intArrayOf(0), 0, 0.0)
        val poly = arrayOf(QCPoint(), QCPoint(), QCPoint(), QCPoint())
        for (i in 0 until n) poly[i] = hullBuf[i]
        val area = abs(qcPolygonSignedArea(poly, n))
        return QuadParts(arrayOf(poly), intArrayOf(n), 1, area)
    }

    val pts = Array(4) { QCPoint(q.p[it]) }
    var sa = qcPolygonSignedArea(pts, 4)
    if (abs(sa) < 1e-12) return QuadParts(arrayOf(emptyPoly), intArrayOf(0), 0, 0.0)
    if (sa < 0) {
        val t = pts[1]; pts[1] = pts[3]; pts[3] = t
        sa = -sa
    }

    var reflexIdx = -1
    for (i in 0..3) {
        val prev = pts[(i + 3) % 4]
        val curr = pts[i]
        val next = pts[(i + 1) % 4]
        val cross = qcPointCross(qcPointSub(curr, prev), qcPointSub(next, curr))
        if (cross < -1e-12) { reflexIdx = i; break }
    }

    if (reflexIdx < 0) {
        return QuadParts(arrayOf(pts), intArrayOf(4), 1, sa)
    }

    val k = reflexIdx
    val p0 = arrayOf(pts[k], pts[(k + 1) % 4], pts[(k + 2) % 4], QCPoint())
    val p1 = arrayOf(pts[k], pts[(k + 2) % 4], pts[(k + 3) % 4], QCPoint())
    return QuadParts(arrayOf(p0, p1), intArrayOf(3, 3), 2, sa)
}

/** 两个四边形的精确交并比（凹四边形拆三角，自相交退化为凸包）。 */
fun qcQuadPolygonIoU(a: QCQuad, b: QCQuad): Double {
    val ab = qcQuadBoundingBox(a)
    val bb = qcQuadBoundingBox(b)
    if (ab.maxX <= bb.minX || bb.maxX <= ab.minX || ab.maxY <= bb.minY || bb.maxY <= ab.minY) return 0.0

    val partsA = decomposeQuad(a)
    val partsB = decomposeQuad(b)
    if (partsA.area <= 0.0 || partsB.area <= 0.0) return 0.0

    var interArea = 0.0
    for (i in 0 until partsA.count) {
        for (j in 0 until partsB.count) {
            val clipped = sutherlandHodgman(partsA.polys[i], partsA.lens[i], partsB.polys[j], partsB.lens[j])
            if (clipped.size >= 3) {
                interArea += abs(qcPolygonSignedArea(clipped.toTypedArray(), clipped.size))
            }
        }
    }
    if (interArea <= 0.0) return 0.0
    val unionArea = partsA.area + partsB.area - interArea
    if (unionArea <= 0.0) return 0.0
    return min(1.0, interArea / unionArea)
}

// ---------------------------------------------------------------------------
// 透视变换
// ---------------------------------------------------------------------------

/** 将单位正方形 (0,0),(1,0),(1,1),(0,1) 映射到 p0,p1,p2,p3 的单应矩阵。 */
fun qcTransformSquareToQuadrilateral(p0: QCPoint, p1: QCPoint, p2: QCPoint, p3: QCPoint): QCTransform {
    val dx3 = p0.x - p1.x + p2.x - p3.x
    val dy3 = p0.y - p1.y + p2.y - p3.y
    if (abs(dx3) < 1e-12 && abs(dy3) < 1e-12) {
        return QCTransform(doubleArrayOf(
            p1.x - p0.x, p2.x - p1.x, p0.x,
            p1.y - p0.y, p2.y - p1.y, p0.y,
            0.0, 0.0, 1.0
        ))
    }
    val dx1 = p1.x - p2.x
    val dx2 = p3.x - p2.x
    val dy1 = p1.y - p2.y
    val dy2 = p3.y - p2.y
    val den = dx1 * dy2 - dx2 * dy1
    if (abs(den) < 1e-15) return QCTransform.zero()
    val invDen = 1.0 / den
    val g = (dx3 * dy2 - dx2 * dy3) * invDen
    val h = (dx1 * dy3 - dx3 * dy1) * invDen
    return QCTransform(doubleArrayOf(
        p1.x - p0.x + g * p1.x, p3.x - p0.x + h * p3.x, p0.x,
        p1.y - p0.y + g * p1.y, p3.y - p0.y + h * p3.y, p0.y,
        g, h, 1.0
    ))
}

private fun qcTransformDeterminant(t: QCTransform): Double {
    val h = t.h
    return h[0] * (h[4] * h[8] - h[5] * h[7]) -
        h[1] * (h[3] * h[8] - h[5] * h[6]) +
        h[2] * (h[3] * h[7] - h[4] * h[6])
}

fun qcTransformIsValid(t: QCTransform): Boolean {
    val h = t.h
    val normSq = h.sumOf { it * it }
    if (normSq.isNaN() || normSq.isInfinite() || normSq == 0.0) return false
    val det = qcTransformDeterminant(t)
    return if (normSq < 1e90) {
        det * det > 1e-28 * normSq * normSq * normSq
    } else {
        val norm = sqrt(normSq)
        abs(det) > 1e-14 * norm * norm * norm
    }
}

private fun qcTransformInvertNoCheck(t: QCTransform): QCTransform? {
    val h = t.h
    val c00 = h[4] * h[8] - h[5] * h[7]
    val c01 = -(h[3] * h[8] - h[5] * h[6])
    val c02 = h[3] * h[7] - h[4] * h[6]
    val c10 = -(h[1] * h[8] - h[2] * h[7])
    val c11 = h[0] * h[8] - h[2] * h[6]
    val c12 = -(h[0] * h[7] - h[1] * h[6])
    val c20 = h[1] * h[5] - h[2] * h[4]
    val c21 = -(h[0] * h[5] - h[2] * h[3])
    val c22 = h[0] * h[4] - h[1] * h[3]
    val det = h[0] * c00 + h[1] * c01 + h[2] * c02
    if (det.isNaN() || det.isInfinite() || abs(det) < 1e-30) return null
    val invDet = 1.0 / det
    return QCTransform(doubleArrayOf(
        c00 * invDet, c10 * invDet, c20 * invDet,
        c01 * invDet, c11 * invDet, c21 * invDet,
        c02 * invDet, c12 * invDet, c22 * invDet
    ))
}

fun qcTransformInvert(t: QCTransform): QCTransform? {
    if (!qcTransformIsValid(t)) return null
    val res = qcTransformInvertNoCheck(t) ?: return null
    return if (qcTransformIsValid(res)) res else null
}

/** 将 p0,p1,p2,p3 映射到单位正方形；不可逆时返回 null。 */
fun qcTransformQuadrilateralToSquare(p0: QCPoint, p1: QCPoint, p2: QCPoint, p3: QCPoint): QCTransform? =
    qcTransformInvert(qcTransformSquareToQuadrilateral(p0, p1, p2, p3))

fun qcTransformMul(a: QCTransform, b: QCTransform): QCTransform {
    val x = a.h
    val y = b.h
    return QCTransform(doubleArrayOf(
        x[0] * y[0] + x[1] * y[3] + x[2] * y[6],
        x[0] * y[1] + x[1] * y[4] + x[2] * y[7],
        x[0] * y[2] + x[1] * y[5] + x[2] * y[8],
        x[3] * y[0] + x[4] * y[3] + x[5] * y[6],
        x[3] * y[1] + x[4] * y[4] + x[5] * y[7],
        x[3] * y[2] + x[4] * y[5] + x[5] * y[8],
        x[6] * y[0] + x[7] * y[3] + x[8] * y[6],
        x[6] * y[1] + x[7] * y[4] + x[8] * y[7],
        x[6] * y[2] + x[7] * y[5] + x[8] * y[8]
    ))
}

/** 计算 src[0..3] -> dst[0..3] 的单应矩阵。 */
fun qcTransformGeneral(src: QCQuad, dst: QCQuad): QCTransform? {
    val sSrc = qcTransformSquareToQuadrilateral(src.p[0], src.p[1], src.p[2], src.p[3])
    val srcToSq = qcTransformInvertNoCheck(sSrc) ?: return null
    val sqToDst = qcTransformSquareToQuadrilateral(dst.p[0], dst.p[1], dst.p[2], dst.p[3])
    if (!qcTransformIsValid(sqToDst)) return null
    val res = qcTransformMul(sqToDst, srcToSq)
    return if (qcTransformIsValid(res)) res else null
}

fun qcTransformProject(t: QCTransform, u: Double, v: Double): QCPoint {
    val h = t.h
    val den = h[6] * u + h[7] * v + h[8]
    if (abs(den) < 1e-15) return qcPointZero()
    return QCPoint((h[0] * u + h[1] * v + h[2]) / den, (h[3] * u + h[4] * v + h[5]) / den)
}

fun qcTransformProjectPoint(t: QCTransform, p: QCPoint) = qcTransformProject(t, p.x, p.y)

// ---------------------------------------------------------------------------
// 正交回归直线
// ---------------------------------------------------------------------------

/** 累积二维边缘点并拟合正交最小二乘直线 Normal·p = c，支持离群点裁剪。 */
class QCRegressionLine {
    private val points = mutableListOf<QCPoint>()
    private var dirInward: QCPoint = qcPointZero()

    var valid: Boolean = false
        private set
    var normal: QCPoint = qcPointZero()
        private set
    var c: Double = 0.0
        private set

    val count: Int get() = points.size

    fun addPoint(p: QCPoint) {
        points.add(QCPoint(p))
        valid = false
    }

    fun pointsSnapshot(): List<QCPoint> = points.map { QCPoint(it) }

    fun distanceToPoint(p: QCPoint): Double = abs(qcPointDot(normal, p) - c)

    fun setDirectionInward(d: QCPoint) {
        dirInward = QCPoint(d)
        if (valid && qcPointDot(normal, d) < 0.0) {
            normal = qcPointNeg(normal)
            c = -c
        }
    }

    /** 样本数 >= 5 且沿切线方向跨度 >= 8 像素时视为高分辨率边缘。 */
    fun isHighResolution(): Boolean {
        if (!valid || points.size < 5) return false
        val tangent = QCPoint(-normal.y, normal.x)
        var minProj = qcPointDot(tangent, points[0])
        var maxProj = minProj
        for (i in 1 until points.size) {
            val proj = qcPointDot(tangent, points[i])
            minProj = min(minProj, proj)
            maxProj = max(maxProj, proj)
        }
        return maxProj - minProj >= 8.0
    }

    fun evaluate(maxDistance: Double, trim: Boolean): Boolean {
        valid = false
        if (points.size < 2) return false
        var pts = points.map { QCPoint(it) }.toTypedArray()
        var n = pts.size
        var fit = fitOrthogonalLine(pts, n) ?: return false
        var normal = fit.first
        var c = fit.second

        if (maxDistance > 0.0) {
            var worst = worstPointDist(pts, n, normal, c)
            if (worst.second > maxDistance) {
                if (!trim) return false
                var minPts = (points.size + 1) / 2
                if (minPts < 2) minPts = 2
                while (worst.second > maxDistance && n > minPts) {
                    for (i in worst.first until n - 1) pts[i] = pts[i + 1]
                    n--
                    fit = fitOrthogonalLine(pts, n) ?: return false
                    normal = fit.first
                    c = fit.second
                    worst = worstPointDist(pts, n, normal, c)
                }
                if (worst.second > maxDistance) return false
                if (n != points.size) {
                    points.clear()
                    for (i in 0 until n) points.add(pts[i])
                }
            }
        }

        if (qcPointLenSq(dirInward) > 0.0 && qcPointDot(normal, dirInward) < 0.0) {
            normal = qcPointNeg(normal)
            c = -c
        }
        this.normal = normal
        this.c = c
        this.valid = true
        return true
    }

    private fun fitOrthogonalLine(pts: Array<QCPoint>, n: Int): Pair<QCPoint, Double>? {
        if (n < 2) return null
        var meanX = 0.0
        var meanY = 0.0
        for (i in 0 until n) { meanX += pts[i].x; meanY += pts[i].y }
        val invN = 1.0 / n
        meanX *= invN; meanY *= invN
        var sumXX = 0.0; var sumYY = 0.0; var sumXY = 0.0
        for (i in 0 until n) {
            val dx = pts[i].x - meanX
            val dy = pts[i].y - meanY
            sumXX += dx * dx; sumYY += dy * dy; sumXY += dx * dy
        }
        if (sumXX + sumYY < 1e-18) return null
        val angle = 0.5 * atan2(2.0 * sumXY, sumXX - sumYY)
        val normal = QCPoint(-sin(angle), cos(angle))
        return Pair(normal, qcPointDot(normal, QCPoint(meanX, meanY)))
    }

    private fun worstPointDist(pts: Array<QCPoint>, n: Int, normal: QCPoint, c: Double): Pair<Int, Double> {
        var worstIdx = 0
        var worstDist = -1.0
        for (i in 0 until n) {
            val d = abs(qcPointDot(normal, pts[i]) - c)
            if (d > worstDist) { worstDist = d; worstIdx = i }
        }
        return Pair(worstIdx, worstDist)
    }
}

/** 计算两条有效且不平行的回归直线交点。 */
fun qcRegressionLineIntersect(l1: QCRegressionLine, l2: QCRegressionLine): QCPoint? {
    if (!l1.valid || !l2.valid) return null
    val n1 = l1.normal
    val n2 = l2.normal
    val det = n1.x * n2.y - n1.y * n2.x
    if (abs(det) < 1e-9) return null
    val x = (l1.c * n2.y - l2.c * n1.y) / det
    val y = (n1.x * l2.c - n2.x * l1.c) / det
    return QCPoint(x, y)
}
