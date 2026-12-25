cd /bin
write build/jniLibs/armeabi-v7a/libnqptp.so nqptp
set_inode_field nqptp mode 0100755
set_inode_field nqptp uid 0
set_inode_field nqptp gid 2000
ea_set -f firmware/label-system-file.bin nqptp security.selinux
cd /etc/init
write firmware/nqptp.rc nqptp.rc
set_inode_field nqptp.rc mode 0100644
set_inode_field nqptp.rc uid 0
set_inode_field nqptp.rc gid 0
ea_set -f firmware/label-system-file.bin nqptp.rc security.selinux
