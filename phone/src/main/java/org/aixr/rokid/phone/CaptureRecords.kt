package org.aixr.rokid.phone
import java.io.File
object CaptureRecords {
    fun delete(root:File,record:File,active:File?):Boolean{
        val base=root.canonicalFile;val target=record.canonicalFile
        require(target.parentFile==base&&target.name.matches(Regex("capture-[0-9]+"))){"仅允许删除采集目录中的单条记录"}
        require(active==null||target!=active.canonicalFile){"正在录制的记录不能删除"}
        if(!target.exists())return false
        require(target.isDirectory)
        // Reject links escaping the record before recursive removal.
        require(target.walkTopDown().all{it.canonicalFile.toPath().startsWith(target.toPath())})
        return target.deleteRecursively()
    }
}
