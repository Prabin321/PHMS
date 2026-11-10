package com.phms.app

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.phms.app.ui.theme.PHMSTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.Button //import for checking validity of password and Register Button
//for the phone keyword
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

@Composable
//it describes the registration screen
fun RegistrationScreen() {
    val title = "Create your PHMS account" //variable storing the text, val can't be reassigned, string
    var firstName by remember {mutableStateOf("")} //state by which compose notices changes and remembers its values
    var lastName by remember {mutableStateOf("")}
    var email by remember {mutableStateOf("")}//state declaration for email
    var phoneNumber by remember {mutableStateOf("")}//state declaration for Phone Number
    var userID by remember {mutableStateOf("")}//state declaration for User ID
    var password by remember {mutableStateOf("")}//state declaration for password
    var confirmPassword by remember {mutableStateOf("")}//state declaration for confirm password
    var securityQuestion by remember {mutableStateOf("")}
    var securityAnswer by remember {mutableStateOf("")}
    var questionMenuExpanded by remember {mutableStateOf(false)}//it checks whether the menu is visible, false means not visible
    val securityQuestions = listOf(
        "What is your birth city?",
        "What is your mother's maiden name?",
        "What is your favorite pet?",
        "What was your childhood nickname?"

    )
    var message by remember {mutableStateOf("")}//state which stores feedback after we click the Register button
    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(23.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(title) //text() display its title, same as Text(text = title)

        OutlinedTextField(
            value = firstName,
            onValueChange = { newText -> firstName = newText },
            label = { Text("First Name") }
        )
        OutlinedTextField(
            value = lastName,
            onValueChange = { newText -> lastName = newText },
            label = { Text("Last Name") }
        )
        OutlinedTextField(
            value = email,
            onValueChange = { newText -> email = newText },
            label = { Text("Email") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Email
            )
        )
        OutlinedTextField(
            value = phoneNumber,
            onValueChange = { newText -> phoneNumber = newText },
            label = { Text("Phone Number") },
            singleLine = true,
            keyboardOptions = KeyboardOptions( //tells which keyboard is appropriate
                keyboardType = KeyboardType.Phone
            )
        )
        OutlinedTextField(
            value = userID,
            onValueChange = { newText -> userID = newText },
            label = { Text("User ID") },
            singleLine = true,
            supportingText = {
                Text("At least 8 characters. Letters and numbers only.")
            }
        )
        OutlinedTextField(
            value = password,
            onValueChange = { newText -> password = newText },
            label = { Text("Password") },
            visualTransformation = PasswordVisualTransformation(),//this displays dots instead of actual characters
            singleLine = true
        )
        OutlinedTextField(
            value = confirmPassword,
            onValueChange = { newText -> confirmPassword = newText },
            label = { Text("Confirm Password") },
            visualTransformation = PasswordVisualTransformation(), //hiding password characters
            singleLine = true
        )
        Button(
            onClick = { questionMenuExpanded = true }
        ) {
            Text(
                text = if (securityQuestion.isBlank()) {
                    "Select a security question"
                } else {
                    securityQuestion
                }
            )
        }
        DropdownMenu(
            expanded = questionMenuExpanded,
            onDismissRequest = { questionMenuExpanded = false }
        ) {
            securityQuestions.forEach { question ->
                DropdownMenuItem(
                    text = { Text(question) },
                    onClick = {
                        securityQuestion = question
                        questionMenuExpanded = false

                    }
                )
            }
        }

        OutlinedTextField(
            value = securityAnswer,
            onValueChange = {newText -> securityAnswer = newText},
            label = {Text("Security Answer")},
            singleLine = true
        )
        //adding the Register button
        Button(
            onClick = { //runs when button is clicked
                if(firstName.isBlank()) {
                    message = "First Name is required"
                }else if(lastName.isBlank()){
                    message = "Last Name is required"
                }else if(email.isBlank()) {
                    message = "Email is required"
                }else if(phoneNumber.isBlank()) {
                    message = "Phone number is required"
                }else if(userID.isBlank()) {
                    message = "User ID is required"
                }else if(userID.length < 8) {
                    message = "User ID must contain at least 8 characters"
                }else if(!userID.all{it.isLetterOrDigit()}) {
                    message = "User ID must contain only letters and numbers"
                }else if(password.isBlank() || confirmPassword.isBlank()) { //if one of the password fields is empty
                    message = "Password fields cannot be empty"
                }else if(!password.any{it.isLetter()}) {
                    message = "Password must contain a letter"
                }else if(!password.any{it.isDigit()}) {
                    message = "Password must contain a number"
                }else if(!password.any{it.isUpperCase()}) {
                    message = "Password must contain an uppercase letter"
                }else if(!password.any{!it.isLetterOrDigit() && !it.isWhitespace()}) {
                    message = "Password must contain a special character"
                }else if(securityQuestion.isBlank()) {
                    message = "Please select a security question"
                }else if(securityAnswer.isBlank()) {
                    message = "Security answer is required"
                }else if(password == confirmPassword){ //checks if both passwords are matches
                    message = "Passwords match"
                }else{
                    message = "Passwords do not match"
                }
            }
        ){
            Text("Submit")
        }
        Text(text = message)
    }


}

@Preview(showBackground = true)
@Composable
//showing the screen inside android studio
fun RegistrationScreenPreview() {
    PHMSTheme { //it applies our project styling
        RegistrationScreen()
    }
}