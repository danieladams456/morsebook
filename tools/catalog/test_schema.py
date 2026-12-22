import unittest
from google.protobuf.descriptor_pb2 import FileDescriptorProto, FieldDescriptorProto

from schema import compare


class SchemaTest(unittest.TestCase):
    def setUp(self):
        self.base = FileDescriptorProto(package="v1")
        book = self.base.message_type.add(name="Book")
        book.reserved_range.add(start=3, end=4)
        book.field.add(name="id", number=1, type=FieldDescriptorProto.TYPE_STRING)
        book.enum_type.add(name="Quality").value.add(name="COVER", number=1)
        self.current = FileDescriptorProto.FromString(self.base.SerializeToString())
        self.book = self.current.message_type[0]

    def test_addition(self):
        self.book.field.add(name="title", number=2, type=FieldDescriptorProto.TYPE_STRING)
        compare(self.base, self.current)

    def test_retiring_an_enum_field_requires_reserving_its_number(self):
        self.base.message_type[0].field.add(name="quality", number=9, type=FieldDescriptorProto.TYPE_ENUM,
                                            type_name=".v1.Book.Quality")
        self.book.ClearField("enum_type")
        self.book.field.add(name="quality", number=10, type=FieldDescriptorProto.TYPE_INT32)
        with self.assertRaises(ValueError):
            compare(self.base, self.current)
        self.book.reserved_range.add(start=9, end=10)
        compare(self.base, self.current)

    def test_incompatible_changes(self):
        field = self.book.field[0]
        for attribute, value in [("name", "reused"), ("type", FieldDescriptorProto.TYPE_INT32),
                                 ("label", FieldDescriptorProto.LABEL_REPEATED)]:
            setattr(field, attribute, value)
            with self.assertRaises(ValueError):
                compare(self.base, self.current)
            field.CopyFrom(self.base.message_type[0].field[0])
        self.book.enum_type[0].value[0].number = 2
        with self.assertRaises(ValueError):
            compare(self.base, self.current)
        self.book.enum_type[0].value[0].number = 1
        self.book.ClearField("reserved_range")
        with self.assertRaises(ValueError):
            compare(self.base, self.current)
